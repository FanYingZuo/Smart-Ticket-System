package com.smartticket.kb.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.PlainJWT;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Token 驗證（architecture.md 4.1、4.2、9.3）：使用真實內嵌 Tomcat 與正式的 JwtDecoder。
 * 角色權限由文章 API 的測試涵蓋；這裡以不存在的 /api 路徑確認通過驗證（回 404）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1"})
@ExtendWith(OutputCaptureExtension.class)
class AuthenticationTest {

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ApplicationContext context;

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    @Test
    void missingToken_returns401AndLogsOneWarning(CapturedOutput output) throws Exception {
        assertUnauthorized(send(output, "/api/articles", null), "未帶 Bearer Token", "Bearer");
    }

    static Stream<Arguments> invalidTokens() {
        Instant now = Instant.now();
        return Stream.of(
                invalid("不是 JWT", () -> "not-a-jwt"),
                invalid("已過期", () -> TestTokens.sign(TestTokens.claims()
                        .issueTime(Date.from(now.minusSeconds(900)))
                        .expirationTime(Date.from(now.minusSeconds(300))).build())),
                invalid("沒有 exp", () -> TestTokens.sign(TestTokens.claims().expirationTime(null).build())),
                invalid("issuer 錯誤", () -> TestTokens.sign(TestTokens.claims()
                        .issuer("http://keycloak.test/realms/other").build())),
                invalid("簽章錯誤", () -> TestTokens.sign(
                        TestTokens.claims().build(), TestTokens.untrustedKey())),
                invalid("未簽章", () -> new PlainJWT(TestTokens.claims().build()).serialize()),
                invalid("ID Token（typ=ID）", () -> TestTokens.sign(
                        TestTokens.claims().claim("typ", "ID").build())),
                invalid("沒有 typ", () -> TestTokens.sign(TestTokens.claims().claim("typ", null).build())));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidTokens")
    void invalidToken_returns401WithoutLeakingDetails(
            String description, Supplier<String> tokenSupplier, CapturedOutput output) throws Exception {
        String token = tokenSupplier.get();

        Exchange exchange = send(output, "/api/articles", "Bearer " + token);

        assertUnauthorized(exchange, "Token 無效", "Bearer error=\"invalid_token\"");
        assertThat(exchange.log()).doesNotContain(token);
        assertThat(exchange.log()).doesNotContain(token.split("\\.")[0]);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/no-such-path", "/error", "/actuator/info"})
    void otherPathsWithoutToken_return401(String path, CapturedOutput output) throws Exception {
        assertUnauthorized(send(output, path, null), "未帶 Bearer Token", "Bearer");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Bearer not-a-jwt"})
    void health_doesNotRequireValidToken(String authorization) throws Exception {
        HttpResponse<String> response = client.send(
                request("/actuator/health", authorization.isEmpty() ? null : authorization, "health-1"),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(response.body()).get("status").asText()).isEqualTo("UP");
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
    }

    /** kb-service 不記錄操作者，因此不要求 preferred_username。 */
    @Test
    void validToken_passesAuthenticationWithoutSession(CapturedOutput output) throws Exception {
        String token = TestTokens.sign(TestTokens.claims().claim("preferred_username", null).build());

        Exchange exchange = send(output, "/api/no-such-path", "Bearer " + token);

        assertThat(exchange.response().statusCode()).isEqualTo(404);
        assertThat(exchange.response().headers().allValues("set-cookie")).isEmpty();
        assertThat(exchange.log()).doesNotContain(token);
    }

    /** 服務不自行管理帳號：不可出現 Spring Boot 的預設使用者與產生的密碼。 */
    @Test
    void noDefaultUserIsCreated(CapturedOutput output) {
        assertThat(context.getBeanNamesForType(UserDetailsService.class)).isEmpty();
        assertThat(output.getAll()).doesNotContain("generated security password");
    }

    private static Arguments invalid(String description, Supplier<String> token) {
        return Arguments.of(description, token);
    }

    private void assertUnauthorized(Exchange exchange, String message, String challenge) throws Exception {
        HttpResponse<String> response = exchange.response();
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().allValues("X-Request-Id")).containsExactly(exchange.id());
        assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly(challenge);
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
        JsonNode body = objectMapper.readTree(response.body());
        List<String> fields = new ArrayList<>();
        body.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactly("code", "message");
        assertThat(body.get("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(body.get("message").asText()).isEqualTo(message);
        // 整個請求期間（所有 logger）只有錯誤紀錄這一行 WARN／ERROR
        assertThat(exchange.log().lines()
                .filter(line -> line.contains(" WARN [") || line.contains(" ERROR [")))
                .singleElement()
                .satisfies(line -> assertThat(line)
                        .contains(" WARN [" + exchange.id() + "] ", "ErrorLogValve")
                        .endsWith("-> 401 UNAUTHORIZED：" + message));
    }

    private record Exchange(HttpResponse<String> response, String id, String log) {
    }

    /** 送出請求並等到它的錯誤紀錄出現（紀錄在回應送出之後才寫入）。 */
    private Exchange send(CapturedOutput output, String path, String authorization) throws Exception {
        int start = output.getAll().length();
        String id = UUID.randomUUID().toString();
        HttpResponse<String> response =
                client.send(request(path, authorization, id), HttpResponse.BodyHandlers.ofString());
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (output.getAll().substring(start).lines()
                    .anyMatch(line -> line.contains("ErrorLogValve") && line.contains("[" + id + "]"))) {
                Thread.sleep(100);
                return new Exchange(response, id, output.getAll().substring(start));
            }
            Thread.sleep(20);
        }
        throw new AssertionError("沒有出現錯誤紀錄，實際輸出：\n" + output.getAll().substring(start));
    }

    private HttpRequest request(String path, String authorization, String id) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header("X-Request-Id", id);
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        return builder.build();
    }
}

package com.smartticket.ticket.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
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

/** Token 驗證（architecture.md 4.1、4.2、9.3）：使用真實內嵌 Tomcat 與正式的 JwtDecoder。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1"})
@ExtendWith(OutputCaptureExtension.class)
class AuthenticationTest {

    private static final String BODY = "{\"toStatus\":\"PENDING\"}";

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ApplicationContext context;

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    @Test
    void missingToken_returns401AndLogsOneImportantWarning(CapturedOutput output) throws Exception {
        Long id = assignedTicket();

        Exchange exchange = transition(output, id, null);

        assertUnauthorized(exchange, "未帶 Bearer Token", "Bearer");
        assertSingleLogRecord(exchange, id);
        assertUnchanged(id);
    }

    static Stream<Arguments> invalidTokens() {
        Instant now = Instant.now();
        return Stream.of(
                invalid("不是 JWT", () -> "not-a-jwt"),
                invalid("已過期", () -> TestTokens.sign(TestTokens.claims()
                        .issueTime(Date.from(now.minusSeconds(900)))
                        .expirationTime(Date.from(now.minusSeconds(300))).build())),
                invalid("沒有 exp", () -> TestTokens.sign(TestTokens.claims().expirationTime(null).build())),
                invalid("尚未生效", () -> TestTokens.sign(TestTokens.claims()
                        .notBeforeTime(Date.from(now.plusSeconds(300))).build())),
                invalid("issuer 錯誤", () -> TestTokens.sign(TestTokens.claims()
                        .issuer("http://keycloak.test/realms/other").build())),
                invalid("沒有 issuer", () -> TestTokens.sign(TestTokens.claims().issuer(null).build())),
                invalid("簽章錯誤", () -> TestTokens.sign(
                        TestTokens.claims().build(), TestTokens.untrustedKey())),
                invalid("未知的 kid", AuthenticationTest::unknownKeyToken),
                invalid("未簽章", () -> new PlainJWT(TestTokens.claims().build()).serialize()),
                invalid("HS256", AuthenticationTest::hmacToken),
                invalid("ID Token（typ=ID）", () -> TestTokens.sign(
                        TestTokens.claims().claim("typ", "ID").build())),
                invalid("沒有 typ", () -> TestTokens.sign(TestTokens.claims().claim("typ", null).build())),
                invalid("沒有 preferred_username", () -> TestTokens.sign(
                        TestTokens.claims().claim("preferred_username", null).build())),
                invalid("preferred_username 空白", () -> TestTokens.sign(
                        TestTokens.claims().claim("preferred_username", "   ").build())),
                invalid("preferred_username 空字串", () -> TestTokens.sign(
                        TestTokens.claims().claim("preferred_username", "").build())),
                invalid("preferred_username 不是字串", () -> TestTokens.sign(
                        TestTokens.claims().claim("preferred_username", 42).build())));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidTokens")
    void invalidToken_returns401WithoutLeakingDetails(
            String description, Supplier<String> tokenSupplier, CapturedOutput output) throws Exception {
        Long id = assignedTicket();
        String token = tokenSupplier.get();

        Exchange exchange = transition(output, id, "Bearer " + token);

        assertUnauthorized(exchange, "Token 無效", "Bearer error=\"invalid_token\"");
        assertSingleLogRecord(exchange, id);
        assertThat(exchange.log()).doesNotContain(token);
        assertThat(exchange.log()).doesNotContain(token.split("\\.")[0]);
        assertUnchanged(id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Basic dXNlcjpGQUtFU0VDUkVU", "FAKESECRET"})
    void nonBearerAuthorization_isTreatedAsMissingToken(String authorization, CapturedOutput output)
            throws Exception {
        Long id = assignedTicket();

        Exchange exchange = transition(output, id, authorization);

        assertUnauthorized(exchange, "未帶 Bearer Token", "Bearer");
        assertThat(exchange.log()).doesNotContain(authorization);
        assertUnchanged(id);
    }

    @Test
    void malformedBearerHeader_returns401(CapturedOutput output) throws Exception {
        Long id = assignedTicket();

        Exchange exchange = transition(output, id, "Bearer FAKE SECRET");

        assertUnauthorized(exchange, "Token 無效", "Bearer error=\"invalid_token\"");
        assertThat(exchange.log()).doesNotContain("FAKE SECRET");
        assertUnchanged(id);
    }

    @Test
    void tokenInQueryString_isNotAccepted(CapturedOutput output) throws Exception {
        String token = TestTokens.valid();

        Exchange exchange = send(output, "GET", "/api/tickets?access_token=" + token, null);

        assertUnauthorized(exchange, "未帶 Bearer Token", "Bearer");
        assertThat(exchange.log()).doesNotContain(token);
    }

    /** 未通過驗證時不透露路徑是否存在；直接請求 /error 也需要 Token。 */
    @ParameterizedTest
    @ValueSource(strings = {"/no-such-path", "/error", "/actuator", "/actuator/info", "/actuator/health/x"})
    void otherPathsWithoutToken_return401(String path, CapturedOutput output) throws Exception {
        Exchange exchange = send(output, "GET", path, null);

        assertUnauthorized(exchange, "未帶 Bearer Token", "Bearer");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Bearer not-a-jwt"})
    void health_doesNotRequireValidToken(String authorization) throws Exception {
        HttpResponse<String> response = client.send(
                request("GET", "/actuator/health", authorization.isEmpty() ? null : authorization, "health-1"),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(response.body()).get("status").asText()).isEqualTo("UP");
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
    }

    @Test
    void validToken_recordsPreferredUsernameWithoutSession() throws Exception {
        Long id = assignedTicket();
        String token = TestTokens.sign(TestTokens.claims().claim("preferred_username", "alice.chen").build());

        HttpResponse<String> response = client.send(
                request("PUT", "/api/tickets/" + id + "/transition", "Bearer " + token, "valid-1"),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("X-Request-Id")).containsExactly("valid-1");
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
        assertThat(statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(id))
                .extracting(StatusTransition::getChangedBy)
                .containsExactly("alice.chen");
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

    private static String unknownKeyToken() {
        try {
            return TestTokens.sign(TestTokens.claims().build(),
                    new RSAKeyGenerator(2048).keyID("unknown-key").generate());
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hmacToken() {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), TestTokens.claims().build());
        try {
            jwt.sign(new MACSigner("test-only-hmac-key-0123456789-abcdefghij"));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        return jwt.serialize();
    }

    private void assertUnauthorized(Exchange exchange, String message, String challenge) throws Exception {
        HttpResponse<String> response = exchange.response();
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().allValues("X-Request-Id")).containsExactly(exchange.id());
        // 只有固定的挑戰字串，不含框架放入的 error_description
        assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly(challenge);
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
        JsonNode body = objectMapper.readTree(response.body());
        List<String> fields = new ArrayList<>();
        body.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactly("code", "message");
        assertThat(body.get("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(body.get("message").asText()).isEqualTo(message);
        assertThat(exchange.log().lines().filter(line -> line.contains("ErrorLogValve")))
                .singleElement()
                .satisfies(line -> assertThat(line)
                        .contains(" WARN [" + exchange.id() + "] ")
                        .endsWith("-> 401 UNAUTHORIZED：" + message));
    }

    /** 整個請求期間（所有 logger）只有錯誤紀錄這一行 WARN／ERROR。 */
    private static void assertSingleLogRecord(Exchange exchange, Long ticketId) {
        assertThat(exchange.log().lines()
                .filter(line -> line.contains(" WARN [") || line.contains(" ERROR [")))
                .singleElement()
                .satisfies(line -> assertThat(line)
                        .contains("PUT /api/tickets/" + ticketId + "/transition -> 401"));
    }

    private Long assignedTicket() {
        Ticket ticket = new Ticket();
        ticket.setTitle("身分驗證測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId(TestTokens.SUBJECT);
        ticket.setAssigneeId(TestTokens.ENGINEER_ID);
        ticket.setStatus(TicketStatus.ASSIGNED);
        return ticketRepository.save(ticket).getId();
    }

    private void assertUnchanged(Long id) {
        assertThat(ticketRepository.findById(id).orElseThrow().getStatus()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(id)).isEmpty();
    }

    private record Exchange(HttpResponse<String> response, String id, String log) {
    }

    private Exchange transition(CapturedOutput output, Long id, String authorization) throws Exception {
        return send(output, "PUT", "/api/tickets/" + id + "/transition", authorization);
    }

    /** 送出請求並等到它的錯誤紀錄出現（紀錄在回應送出之後才寫入）。 */
    private Exchange send(CapturedOutput output, String method, String path, String authorization)
            throws Exception {
        int start = output.getAll().length();
        String id = UUID.randomUUID().toString();
        HttpResponse<String> response = client.send(
                request(method, path, authorization, id), HttpResponse.BodyHandlers.ofString());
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

    private HttpRequest request(String method, String path, String authorization, String id) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header("X-Request-Id", id)
                .header("Content-Type", "application/json")
                .method(method, "PUT".equals(method)
                        ? HttpRequest.BodyPublishers.ofString(BODY) : HttpRequest.BodyPublishers.noBody());
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        return builder.build();
    }
}

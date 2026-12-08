package com.smartticket.dashboard.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 取不到驗證金鑰（例如 Keycloak 停止）：服務仍能啟動、健康檢查不受影響；
 * 帶 Token 的請求回 500（不是 Token 的錯），紀錄與回應都不含框架例外原文。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class SigningKeyUnavailableTest {

    private static final String JWKS_PATH = "/unreachable-jwks";
    /** 任何需要驗證 Token 的路徑；驗證在進入 controller 之前就失敗 */
    private static final String PROTECTED_PATH = "/api/dashboard/engineer-load";

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void unreachableKeys(DynamicPropertyRegistry registry) {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> TestTokens.ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> "http://127.0.0.1:" + closedPort + JWKS_PATH);
    }

    @Test
    void tokenRequest_returns500WithSanitizedErrorRecord(CapturedOutput output) throws Exception {
        int start = output.getAll().length();
        String id = UUID.randomUUID().toString();
        String token = TestTokens.sign(TestTokens.claims().build());

        HttpResponse<String> response = send(PROTECTED_PATH, "Bearer " + token, id);

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.headers().allValues("X-Request-Id")).containsExactly(id);
        assertThat(response.body())
                .doesNotContain(token, JWKS_PATH, "Exception", "Jwt", "Connection", "I/O error", "trace");

        String log = awaitRecord(output, start, id);
        assertThat(log.lines().filter(line -> line.contains(" WARN [") || line.contains(" ERROR [")))
                .singleElement()
                .satisfies(line -> assertThat(line)
                        .contains(" ERROR [" + id + "] ", "ErrorLogValve",
                                "GET " + PROTECTED_PATH + " -> 500：無法驗證 Token：身分驗證服務異常（例如無法取得驗證金鑰）"
                                        + "；例外類型 org.springframework.security.authentication."
                                        + "AuthenticationServiceException"));
        // 堆疊保留例外類型與 cause 鏈，但沒有訊息原文
        assertThat(log)
                .contains("\tat ", "Caused by: ")
                .doesNotContain(token, JWKS_PATH, "Connection refused", "I/O error", "Servlet.service()");
    }

    @Test
    void healthAndMissingToken_doNotNeedSigningKeys() throws Exception {
        assertThat(send("/actuator/health", null, "health-1").statusCode()).isEqualTo(200);
        assertThat(send(PROTECTED_PATH, null, "missing-1").statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> send(String path, String authorization, String id) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(30))
                .header("X-Request-Id", id);
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String awaitRecord(CapturedOutput output, int start, String id) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (output.getAll().substring(start).lines()
                    .anyMatch(line -> line.contains("ErrorLogValve") && line.contains("[" + id + "]"))) {
                Thread.sleep(100);
                return output.getAll().substring(start);
            }
            Thread.sleep(20);
        }
        throw new AssertionError("沒有出現錯誤紀錄，實際輸出：\n" + output.getAll().substring(start));
    }
}

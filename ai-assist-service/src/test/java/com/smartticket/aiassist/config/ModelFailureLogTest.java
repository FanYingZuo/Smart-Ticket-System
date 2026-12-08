package com.smartticket.aiassist.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartticket.aiassist.security.TestTokens;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 只憑 request id 就分得出模型呼叫為何失敗，且紀錄不含回應內容、輸入與金鑰（architecture.md 4.2）。
 * 分類與 chat 兩條路徑都驗證 WARN 行與 503 的 ERROR 行。模型是本機假伺服器。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.ai.openai.api-key=test-fake-key",
        "ai.model-http.read-timeout=500ms",
        "ai.triage.timeout=15s",
        "ai.assistant.timeout=15s"
})
@ExtendWith(OutputCaptureExtension.class)
class ModelFailureLogTest {

    private static final String SECRET = "FAKESECRET";

    private static volatile int status;
    private static volatile long headerDelayMillis;
    private static volatile long bodyDelayMillis;

    private static final String MODEL_URL = startModel();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
        registry.add("spring.ai.openai.base-url", () -> MODEL_URL);
    }

    @LocalServerPort
    private int port;

    @BeforeEach
    void reset() {
        status = 200;
        headerDelayMillis = 0;
        bodyDelayMillis = 0;
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 429, 500})
    void errorStatus_isLogged(int failureStatus, CapturedOutput output) throws Exception {
        status = failureStatus;

        assertBothPaths(port, output, "status=" + failureStatus + ", rootCause=");
    }

    @Test
    void readTimeoutBeforeHeaders_isLogged(CapturedOutput output) throws Exception {
        headerDelayMillis = 2000;

        assertBothPaths(port, output, "rootCause=SocketTimeoutException");
    }

    @Test
    void readTimeoutInBody_logsStatusAndRootCause(CapturedOutput output) throws Exception {
        bodyDelayMillis = 2000;

        assertBothPaths(port, output, "status=200, rootCause=SocketTimeoutException");
    }

    static void assertBothPaths(int port, CapturedOutput output, String expected) throws Exception {
        String service = TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("SERVICE"))).build());
        assertFailure(port, output, "/internal/triage", service, "{\"title\":\"" + SECRET + "\"}",
                "AI 工單分類失敗：reason=CALL_ERROR", expected);
        assertFailure(port, output, "/api/assistant/chat", TestTokens.valid(),
                "{\"message\":\"" + SECRET + "\"}", "AI 對話呼叫失敗：reason=CALL_ERROR", expected);
        assertThat(output.getAll()).doesNotContain(SECRET, "test-fake-key");
    }

    private static void assertFailure(int port, CapturedOutput output, String path, String token, String body,
            String warning, String expected) throws Exception {
        String requestId = "model-" + UUID.randomUUID();
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Request-Id", requestId)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("AI_UNAVAILABLE").doesNotContain("失敗類型", "rootCause", "status=");
        // 503 的錯誤紀錄（ErrorLogValve）在回應送出後才寫，需等到該行出現。
        // 不能只等「有幾行」：同一個 request id 的 Tomcat 或 WARN 行會先出現，造成提早檢查
        for (int i = 0; i < 250 && lines(output, requestId).stream().noneMatch(ModelFailureLogTest::isErrorLine); i++) {
            Thread.sleep(20);
        }
        assertThat(lines(output, requestId))
                .anySatisfy(line -> assertThat(line).contains("WARN", warning, expected))
                .anySatisfy(line -> assertThat(line)
                        .contains("ERROR", "-> 503 AI_UNAVAILABLE", "失敗類型 CALL_ERROR", expected));
    }

    private static boolean isErrorLine(String line) {
        return line.contains("ERROR") && line.contains("-> 503 AI_UNAVAILABLE");
    }

    private static List<String> lines(CapturedOutput output, String requestId) {
        return output.getAll().lines().filter(line -> line.contains("[" + requestId + "]")).toList();
    }

    private static String startModel() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                byte[] bytes = ("{\"error\":{\"message\":\"" + SECRET + "\"}}").getBytes(StandardCharsets.UTF_8);
                sleep(headerDelayMillis);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.flush();
                    sleep(bodyDelayMillis);
                    out.write(bytes);
                }
            });
            server.setExecutor(Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable);
                thread.setDaemon(true);
                return thread;
            }));
            server.start();
            return "http://127.0.0.1:" + server.getAddress().getPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

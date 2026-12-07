package com.smartticket.aiassist.triage;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.security.TestTokens;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@code POST /internal/triage}（architecture.md 4.1、5.1、9.4）；模型是本機假伺服器。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.ai.openai.api-key=test-fake-key",
        "spring.ai.retry.max-attempts=1",
        "ai.triage.timeout=2s"
})
class InternalTriageApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BODY = "{\"title\":\"無法連網\",\"description\":\"整層樓\"}";

    private static final List<String> MODEL_REQUESTS = new CopyOnWriteArrayList<>();
    private static volatile int modelStatus;
    private static volatile String modelContent;
    private static volatile long modelDelayMillis;

    private static final String MODEL_URL = startModel();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
        registry.add("spring.ai.openai.base-url", () -> MODEL_URL);
    }

    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void reset() {
        MODEL_REQUESTS.clear();
        modelStatus = 200;
        modelDelayMillis = 0;
        modelContent = "{\"category\":\"NETWORK\",\"priority\":\"P2\",\"suggestedTeam\":\"network\","
                + "\"estimatedHours\":4}";
    }

    /** 服務帳號的 Token：沒有 engineer_id，角色只有 SERVICE。 */
    private static String serviceToken() {
        return "Bearer " + TestTokens.sign(TestTokens.claims()
                .claim("preferred_username", "service-account-ticket-service")
                .claim("realm_access", Map.of("roles", List.of("SERVICE")))
                .claim("engineer_id", null)
                .build());
    }

    private static String token(List<String> roles) {
        return "Bearer " + TestTokens.sign(
                TestTokens.claims().claim("realm_access", Map.of("roles", roles)).build());
    }

    @Test
    void serviceAccountGetsClassification() throws Exception {
        HttpResponse<String> response = triage(BODY, serviceToken());

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.size()).isEqualTo(4);
        assertThat(body.get("category").asText()).isEqualTo("NETWORK");
        assertThat(body.get("priority").asText()).isEqualTo("P2");
        assertThat(body.get("suggestedTeam").asText()).isEqualTo("network");
        assertThat(body.get("estimatedHours").asDouble()).isEqualTo(4.0);
    }

    @Test
    void otherCategoryIsAcceptedAndOfferedToModel() throws Exception {
        modelContent = "{\"category\":\"OTHER\",\"priority\":\"P3\",\"suggestedTeam\":\"general\","
                + "\"estimatedHours\":1}";

        HttpResponse<String> response = triage("{\"title\":\"會議室椅子壞了\"}", serviceToken());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(response.body()).get("category").asText()).isEqualTo("OTHER");
        assertThat(MODEL_REQUESTS).singleElement().asString().contains("OTHER");
    }

    @Test
    void missingOrInvalidTokenGets401() throws Exception {
        assertError(triage(BODY, null), 401, "UNAUTHORIZED");
        assertError(triage(BODY, "Bearer not-a-jwt"), 401, "UNAUTHORIZED");
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPLOYEE", "ENGINEER", "ADMIN", "offline_access", "service"})
    void otherRolesGet403(String role) throws Exception {
        assertError(triage(BODY, token(List.of(role))), 403, "FORBIDDEN");
        // 權限檢查先於解析請求內容
        assertError(triage("{", token(List.of(role))), 403, "FORBIDDEN");
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void tokenWithoutRolesGets403() throws Exception {
        assertError(triage(BODY, token(List.of())), 403, "FORBIDDEN");
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void invalidBodyGets400() throws Exception {
        for (String body : List.of("{}", "{\"title\":\" \"}", "{\"title\":\"" + "a".repeat(256) + "\"}",
                "{\"title\":\"t\",\"description\":\"" + "d".repeat(5001) + "\"}", "{")) {
            assertError(triage(body, serviceToken()), 400, "VALIDATION_FAILED");
        }
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void maximumLengthsAreAccepted() throws Exception {
        String body = "{\"title\":\"" + "a".repeat(255) + "\",\"description\":\"" + "d".repeat(5000) + "\"}";

        assertThat(triage(body, serviceToken()).statusCode()).isEqualTo(200);
    }

    @Test
    void modelErrorGets503() throws Exception {
        modelStatus = 500;

        assertError(triage(BODY, serviceToken()), 503, "AI_UNAVAILABLE");
    }

    @Test
    void unusableModelAnswerGets503() throws Exception {
        for (String content : List.of("not json",
                "{\"category\":\"HARDWARE\",\"priority\":\"P2\",\"suggestedTeam\":\"network\",\"estimatedHours\":1}")) {
            modelContent = content;
            assertError(triage(BODY, serviceToken()), 503, "AI_UNAVAILABLE");
        }
    }

    @Test
    void modelTimeoutGets503() throws Exception {
        modelDelayMillis = 4000;

        assertError(triage(BODY, serviceToken()), 503, "AI_UNAVAILABLE");
    }

    private HttpResponse<String> triage(String body, String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/internal/triage"))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", "req-triage-api")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertError(HttpResponse<String> response, int status, String code) throws IOException {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("X-Request-Id")).contains("req-triage-api");
        assertThat(JSON.readTree(response.body()).get("code").asText()).isEqualTo(code);
    }

    private static String startModel() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                MODEL_REQUESTS.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                try {
                    Thread.sleep(modelDelayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                byte[] bytes = JSON.writeValueAsBytes(Map.of(
                        "id", "chatcmpl-test", "object", "chat.completion", "created", 0, "model", "test",
                        "choices", List.of(Map.of("index", 0, "finish_reason", "stop",
                                "message", Map.of("role", "assistant", "content", modelContent)))));
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(modelStatus, bytes.length);
                try (var out = exchange.getResponseBody()) {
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
}

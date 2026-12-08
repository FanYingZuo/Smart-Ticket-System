package com.smartticket.aiassist.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.security.TestTokens;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * RAG 問答（POST /api/assistant/ask）。以本機假的 kb-service 與模型走完整路徑，不連外、不需要金鑰。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.ai.openai.api-key=test-fake-key",
        "spring.ai.retry.max-attempts=1",
        "ai.rag.timeout=2s",
        "ai.rag.kb-service-timeout=1s"
})
class AskApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String QUESTION = "VPN 連不上怎麼辦？";

    private static final List<String> MODEL_REQUESTS = new CopyOnWriteArrayList<>();
    private static final List<KbCall> KB_CALLS = new CopyOnWriteArrayList<>();

    private static volatile String modelReply;
    private static volatile int modelStatus;
    private static volatile long modelDelayMillis;
    private static volatile int kbStatus;
    private static volatile String kbBody;
    private static volatile long kbDelayMillis;

    private static final String MODEL_URL = start(exchange -> {
        MODEL_REQUESTS.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        sleep(modelDelayMillis);
        respond(exchange, modelStatus, modelReply);
    });
    private static final String KB_URL = start(exchange -> {
        KB_CALLS.add(new KbCall(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("X-Request-Id"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        sleep(kbDelayMillis);
        respond(exchange, kbStatus, kbBody);
    });

    record KbCall(String method, String path, String authorization, String requestId, String body) {
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
        registry.add("spring.ai.openai.base-url", () -> MODEL_URL);
        registry.add("ai.rag.kb-service-url", () -> KB_URL);
    }

    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void reset() {
        MODEL_REQUESTS.clear();
        KB_CALLS.clear();
        modelStatus = 200;
        modelReply = completion("預設回答");
        modelDelayMillis = 0;
        kbStatus = 200;
        kbBody = kbResults();
        kbDelayMillis = 0;
    }

    @Test
    void answersFromResultsAtOrAboveThresholdAndListsSourcesOnce() throws Exception {
        // 依 score 排序在程式內完成：kb-service 回傳順序刻意打亂；同一文章的兩段只列一次（取較高分）
        kbBody = kbResults(
                hit("ARTICLE", 12, "VPN 設定", "第一段內容", 0.8),
                hit("TICKET", 7, "舊工單", "工單內容", 0.4),
                hit("ARTICLE", 3, "無關文章", "無關內容", 0.39),
                hit("ARTICLE", 12, "VPN 設定", "第二段內容", 0.9));
        modelReply = completion("請重新連線 VPN");
        String token = TestTokens.bearer();

        HttpResponse<String> response = ask(QUESTION, null, token);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.get("answered").asBoolean()).isTrue();
        assertThat(body.get("answer").asText()).isEqualTo("請重新連線 VPN");
        assertThat(body.get("judgedBy").asText()).isEqualTo("THRESHOLD");
        assertThat(body.get("sources")).hasSize(2);
        assertThat(body.at("/sources/0/sourceType").asText()).isEqualTo("ARTICLE");
        assertThat(body.at("/sources/0/sourceId").asLong()).isEqualTo(12L);
        assertThat(body.at("/sources/0/score").asDouble()).isEqualTo(0.9);
        assertThat(body.at("/sources/1/sourceType").asText()).isEqualTo("TICKET");
        assertThat(body.at("/sources/1/sourceId").asLong()).isEqualTo(7L);
        assertThat(body.at("/sources/1/score").asDouble()).isEqualTo(0.4);

        assertThat(KB_CALLS).singleElement().satisfies(call -> {
            assertThat(call.method()).isEqualTo("POST");
            assertThat(call.path()).isEqualTo("/api/kb/search");
            assertThat(call.authorization()).isEqualTo(token);
            assertThat(call.requestId()).isEqualTo("req-ask-1");
            assertThat(call.body()).contains("\"query\":\"" + QUESTION + "\"").contains("\"topK\":4");
        });
        // 模型只看到門檻以上的結果，低於門檻的內容不得出現在提示中；Token 不送給模型
        assertThat(MODEL_REQUESTS).singleElement().satisfies(sent -> {
            assertThat(sent).contains("第一段內容", "第二段內容", "工單內容");
            assertThat(sent).doesNotContain("無關內容");
            assertThat(sent).doesNotContain(token.substring("Bearer ".length()));
        });
    }

    @Test
    void scoreExactlyAtThresholdIsKept() throws Exception {
        kbBody = kbResults(hit("ARTICLE", 1, "文章", "內容", 0.4));

        JsonNode body = JSON.readTree(ask(QUESTION, null, TestTokens.bearer()).body());

        assertThat(body.get("answered").asBoolean()).isTrue();
        assertThat(body.get("sources")).hasSize(1);
        assertThat(MODEL_REQUESTS).hasSize(1);
    }

    @Test
    void allResultsBelowThresholdDoNotCallModel() throws Exception {
        kbBody = kbResults(
                hit("ARTICLE", 1, "文章", "內容一", 0.39),
                hit("ARTICLE", 2, "文章", "內容二", 0.1));

        JsonNode body = JSON.readTree(ask(QUESTION, null, TestTokens.bearer()).body());

        assertThat(body.get("answered").asBoolean()).isFalse();
        assertThat(body.get("answer").asText()).isEqualTo("知識庫中找不到相關內容，建議建立工單由工程師協助。");
        assertThat(body.get("sources")).isEmpty();
        assertThat(body.get("judgedBy").asText()).isEqualTo("THRESHOLD");
        assertThat(KB_CALLS).hasSize(1);
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void noResultsDoNotCallModel() throws Exception {
        kbBody = kbResults();

        JsonNode body = JSON.readTree(ask(QUESTION, null, TestTokens.bearer()).body());

        assertThat(body.get("answered").asBoolean()).isFalse();
        assertThat(body.get("sources")).isEmpty();
        assertThat(body.get("judgedBy").asText()).isEqualTo("NO_RESULTS");
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void useRagFalseIsAdminOnlyAndSkipsRetrieval() throws Exception {
        String employee = "Bearer " + TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("EMPLOYEE")))
                .build());
        assertError(ask(QUESTION, false, employee), 403, "FORBIDDEN");
        assertThat(KB_CALLS).isEmpty();
        assertThat(MODEL_REQUESTS).isEmpty();

        String admin = "Bearer " + TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("ADMIN")))
                .build());
        modelReply = completion("直接回答");
        JsonNode body = JSON.readTree(ask(QUESTION, false, admin).body());

        assertThat(body.get("answered").asBoolean()).isTrue();
        assertThat(body.get("answer").asText()).isEqualTo("直接回答");
        assertThat(body.get("sources")).isEmpty();
        assertThat(body.get("judgedBy").asText()).isEqualTo("DISABLED");
        assertThat(KB_CALLS).isEmpty();
        assertThat(MODEL_REQUESTS).hasSize(1);
    }

    @Test
    void kbAuthorizationFailuresKeepTheirStatus() throws Exception {
        kbStatus = 401;
        assertError(ask(QUESTION, null, TestTokens.bearer()), 401, "UNAUTHORIZED");

        kbStatus = 403;
        assertError(ask(QUESTION, null, TestTokens.bearer()), 403, "FORBIDDEN");

        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void kbFailuresReturn503() throws Exception {
        kbStatus = 500;
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        kbStatus = 200;
        kbBody = "not json";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        kbBody = kbResults();
        kbDelayMillis = 2000;
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void kbMalformedResultsWithSuccessStatusReturn503WithoutCallingModel() throws Exception {
        // 2xx 但元素為 null：不得拋 NullPointerException（會變成 500）
        kbBody = "{\"results\":[null]}";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        // 缺欄位：不得被補成 sourceId=0、score=0 而被接受
        kbBody = "{\"results\":[{}]}";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        // 單一欄位缺漏或型別不符也視為格式不符（sourceId 為字串、score 缺漏）
        kbBody = "{\"results\":[{\"sourceType\":\"ARTICLE\",\"sourceId\":\"12\",\"title\":\"t\","
                + "\"content\":\"c\",\"score\":0.9}]}";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        kbBody = "{\"results\":[{\"sourceType\":\"ARTICLE\",\"sourceId\":12,\"title\":\"t\","
                + "\"content\":\"c\"}]}";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        // 其中一筆合格、另一筆格式不符，整體仍回 503
        kbBody = "{\"results\":[{\"sourceType\":\"ARTICLE\",\"sourceId\":1,\"title\":\"t\",\"content\":\"c\","
                + "\"score\":0.9}, null]}";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        assertThat(KB_CALLS).hasSize(5);
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void kbNonOkSuccessStatusReturns503() throws Exception {
        kbStatus = 201;
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void kbOtherClientErrorWithErrorFormatIsRelayed() throws Exception {
        kbStatus = 404;
        kbBody = "{\"code\":\"ARTICLE_NOT_FOUND\",\"message\":\"找不到知識庫文章\"}";
        JsonNode body = assertErrorBody(ask(QUESTION, null, TestTokens.bearer()), 404, "ARTICLE_NOT_FOUND");
        assertThat(body.get("message").asText()).isEqualTo("找不到知識庫文章");

        kbStatus = 400;
        kbBody = "{\"code\":\"VALIDATION_FAILED\",\"message\":\"輸入格式錯誤\"}";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 400, "VALIDATION_FAILED");

        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void kbOtherClientErrorNotInErrorFormatReturns503() throws Exception {
        kbStatus = 404;
        kbBody = "Not Found";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        kbBody = "{\"error\":\"not found\"}";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        kbBody = "{\"code\":\"article_not_found\",\"message\":\"小寫錯誤碼\"}";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        kbBody = "{\"code\":\"ARTICLE_NOT_FOUND\"}";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        kbStatus = 500;
        kbBody = "{\"code\":\"ARTICLE_NOT_FOUND\",\"message\":\"5xx 不轉傳\"}";
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "KB_SERVICE_UNAVAILABLE");

        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void modelFailureOrTimeoutReturns503() throws Exception {
        kbBody = kbResults(hit("ARTICLE", 1, "文章", "內容", 0.9));

        modelStatus = 500;
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "AI_UNAVAILABLE");

        modelStatus = 200;
        modelReply = completion("   ");
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "AI_UNAVAILABLE");

        modelReply = completion("太慢的回答");
        modelDelayMillis = 3000;
        assertError(ask(QUESTION, null, TestTokens.bearer()), 503, "AI_UNAVAILABLE");
    }

    @Test
    void questionIsTrimmedAndValidated() throws Exception {
        assertError(ask("   ", null, TestTokens.bearer()), 400, "VALIDATION_FAILED");
        assertError(ask("a".repeat(1001), null, TestTokens.bearer()), 400, "VALIDATION_FAILED");
        assertError(ask(null, null, TestTokens.bearer()), 400, "VALIDATION_FAILED");
        assertThat(KB_CALLS).isEmpty();

        // 去頭尾空白後 1000 字可以通過；送給 kb-service 的是去空白後的內容
        String padded = "  " + "a".repeat(1000) + "  ";
        assertThat(ask(padded, null, TestTokens.bearer()).statusCode()).isEqualTo(200);
        assertThat(KB_CALLS).singleElement().satisfies(call ->
                assertThat(call.body()).contains("\"query\":\"" + "a".repeat(1000) + "\""));
    }

    @Test
    void authenticationAndRoleChecksHappenBeforeCallingKb() throws Exception {
        String twoRoles = "Bearer " + TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("ADMIN", "ENGINEER")))
                .build());
        String serviceOnly = "Bearer " + TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("SERVICE")))
                .build());

        assertError(ask(QUESTION, null, null), 401, "UNAUTHORIZED");
        assertError(ask(QUESTION, null, twoRoles), 403, "FORBIDDEN");
        assertError(ask(QUESTION, null, serviceOnly), 403, "FORBIDDEN");
        assertThat(KB_CALLS).isEmpty();
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    private HttpResponse<String> ask(String question, Boolean useRag, String authorization) throws Exception {
        Map<String, Object> payload = new HashMap<>();
        payload.put("question", question);
        if (useRag != null) {
            payload.put("useRag", useRag);
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/assistant/ask"))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", "req-ask-1")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload)));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertError(HttpResponse<String> response, int status, String code) throws IOException {
        assertErrorBody(response, status, code);
    }

    private static JsonNode assertErrorBody(HttpResponse<String> response, int status, String code)
            throws IOException {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("X-Request-Id")).contains("req-ask-1");
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.get("code").asText()).isEqualTo(code);
        return body;
    }

    private static Map<String, Object> hit(String sourceType, long sourceId, String title, String content,
            double score) {
        return Map.of("sourceType", sourceType, "sourceId", sourceId, "title", title,
                "content", content, "score", score);
    }

    @SafeVarargs
    private static String kbResults(Map<String, Object>... results) {
        try {
            return JSON.writeValueAsString(Map.of("results", List.of(results)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String completion(String content) {
        try {
            return JSON.writeValueAsString(Map.of(
                    "id", "chatcmpl-test", "object", "chat.completion", "created", 0, "model", "test",
                    "choices", List.of(Map.of("index", 0,
                            "message", Map.of("role", "assistant", "content", content),
                            "finish_reason", "stop"))));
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

    private static String start(HttpHandler handler) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", handler);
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

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}

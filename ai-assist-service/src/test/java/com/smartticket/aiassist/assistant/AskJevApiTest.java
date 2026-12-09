package com.smartticket.aiassist.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.RollingFileAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.jev.FakeJevServer;
import com.smartticket.aiassist.jev.JevProperties;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Jev (c) 問答把關走完整的 HTTP 路徑（architecture.md 5.1、5.4、4.2）：真實的 Spring 設定綁定
 * （{@code ai.jev.*}、含 {@code ask-timeout}）、真實的 logback-spring.xml；kb-service、模型與 Jev 都是本機假伺服器。
 * 不連外、不需要真實金鑰。降級事件實際寫入重要層與一般層的檔案。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.ai.openai.api-key=test-fake-key",
        "spring.ai.retry.max-attempts=1",
        "ai.rag.timeout=2s",
        "ai.rag.kb-service-timeout=1s",
        "ai.jev.api-key=" + AskJevApiTest.JEV_KEY,
        // 3 秒：非逾時的正常請求在慢速或高負載環境不致被誤判逾時；逾時測試的上限（8 秒）仍小於 (b) 的 10 秒預設逾時
        "ai.jev.ask-timeout=3s"
})
class AskJevApiTest {

    /** 假金鑰，只出現在測試中。 */
    static final String JEV_KEY = "test-jev-fake-key";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String QUESTION = "Q-SECRET-5501 VPN 連不上怎麼辦？";
    private static final String RAW_MARKER = "RAW-JEV-MARKER-5502";
    private static final String NO_ANSWER = "知識庫中找不到相關內容，建議建立工單由工程師協助。";

    private static final List<String> MODEL_REQUESTS = new CopyOnWriteArrayList<>();
    private static volatile String kbBody;

    private static final FakeJevServer JEV = FakeJevServer.start();
    private static final String MODEL_URL = start(exchange -> {
        MODEL_REQUESTS.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        respond(exchange, 200, completion("模型回答 ANSWER-SECRET-5503"));
    });
    private static final String KB_URL = start(exchange -> {
        exchange.getRequestBody().readAllBytes();
        respond(exchange, 200, kbBody);
    });

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
        registry.add("spring.ai.openai.base-url", () -> MODEL_URL);
        registry.add("ai.rag.kb-service-url", () -> KB_URL);
        registry.add("ai.jev.url", JEV::url);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JevProperties jevProperties;

    private final HttpClient client = HttpClient.newHttpClient();

    @AfterEach
    void releaseBlockedJevRequests() {
        // 逾時測試讓假 Jev 卡住；用戶端已放棄，測試結束時放行卡住的請求
        JEV.release();
    }

    @BeforeEach
    void reset() {
        JEV.reset();
        MODEL_REQUESTS.clear();
        kbBody = kbResults(
                hit("ARTICLE", 12, "VPN 設定 TITLE-HIGH-5511", "CONTENT-HIGH-5521", 0.9),
                hit("ARTICLE", 3, "無關文章 TITLE-LOW-5512", "CONTENT-LOW-5522", 0.2));
    }

    @Test
    void jevAnswerable_handsAllResultsToModelAndReportsJev() throws Exception {
        JEV.respond(200, answerable("0.9"));

        JsonNode body = JSON.readTree(ask(QUESTION, null, requestId()).body());

        assertThat(body.get("answered").asBoolean()).isTrue();
        assertThat(body.get("judgedBy").asText()).isEqualTo("JEV");
        assertThat(body.get("sources")).hasSize(2);
        assertThat(body.at("/sources/0/sourceId").asLong()).isEqualTo(12L);
        assertThat(body.at("/sources/1/sourceId").asLong()).isEqualTo(3L);
        assertThat(body.at("/sources/1/score").asDouble()).isEqualTo(0.2);
        // 低於相關度門檻的那一筆也交給模型
        assertThat(MODEL_REQUESTS).singleElement().satisfies(sent ->
                assertThat(sent).contains("CONTENT-HIGH-5521", "CONTENT-LOW-5522"));
        assertThat(JEV.requestCount()).isEqualTo(1);
        FakeJevServer.Received received = JEV.requests().get(0);
        assertThat(received.authorization()).isEqualTo("Bearer " + JEV_KEY);
        JsonNode jevRequest = JSON.readTree(received.body());
        assertThat(jevRequest.get("model").asText()).isEqualTo("jev-latest");
        assertThat(jevRequest.at("/questions/answerable/type").asText()).isEqualTo("noul");
        assertThat(jevRequest.at("/state/results")).hasSize(2);
    }

    @Test
    void jevNotAnswerable_returnsNotFoundWithoutCallingModel() throws Exception {
        JEV.respond(200, answerable("0.69"));

        JsonNode body = JSON.readTree(ask(QUESTION, null, requestId()).body());

        assertThat(body.get("answered").asBoolean()).isFalse();
        assertThat(body.get("answer").asText()).isEqualTo(NO_ANSWER);
        assertThat(body.get("sources")).isEmpty();
        assertThat(body.get("judgedBy").asText()).isEqualTo("JEV");
        assertThat(MODEL_REQUESTS).isEmpty();
        assertThat(JEV.requestCount()).isEqualTo(1);
    }

    /** Jev 回 5xx：問答照常（200），退回相關度門檻，降級事件寫入重要層與一般層，內容只有題目與失敗類型。 */
    @Test
    void jevServerError_fallsBackToThreshold_andWritesImportantLog() throws Exception {
        JEV.respond(503, RAW_MARKER);
        String requestId = requestId();

        HttpResponse<String> response = ask(QUESTION, null, requestId);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.get("answered").asBoolean()).isTrue();
        assertThat(body.get("judgedBy").asText()).isEqualTo("THRESHOLD");
        assertThat(body.get("sources")).hasSize(1);
        assertThat(body.at("/sources/0/sourceId").asLong()).isEqualTo(12L);
        assertThat(MODEL_REQUESTS).singleElement().satisfies(sent ->
                assertThat(sent).contains("CONTENT-HIGH-5521").doesNotContain("CONTENT-LOW-5522"));
        assertThat(JEV.requestCount()).isEqualTo(1);
        assertDegradationInLogFiles(requestId, "UPSTREAM_ERROR");
    }

    /** 設定檔綁定：問答用 ask-timeout（本測試設為 3 秒），(b) 的 timeout 仍是預設的 10 秒，門檻 0.7。 */
    @Test
    void askTimeoutIsBoundFromConfiguration() {
        assertThat(jevProperties.askTimeout()).isEqualTo(Duration.ofSeconds(3));
        assertThat(jevProperties.timeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(jevProperties.threshold()).isEqualTo(0.7);
        assertThat(jevProperties.apiKeyConfigured()).isTrue();
    }

    /** Jev 逾時（ai.jev.ask-timeout=3s，假 Jev 卡住不回）：退回相關度門檻，記一筆 TIMEOUT 降級事件。 */
    @Test
    void jevTimeout_fallsBackToThreshold_andWritesImportantLog() throws Exception {
        JEV.blockRequests();
        String requestId = requestId();

        long start = System.nanoTime();
        HttpResponse<String> response = ask(QUESTION, null, requestId);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        // 用的是 ask-timeout（3 秒），不是 (b) 的 timeout（10 秒）；上限 8 秒小於 10 秒，仍可擊殺誤用 (b) 逾時，不靠精確計時
        assertThat(elapsed).as("逾時以 ask-timeout 計").isLessThan(Duration.ofSeconds(8));
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.get("judgedBy").asText()).isEqualTo("THRESHOLD");
        assertThat(body.get("answered").asBoolean()).isTrue();
        assertThat(body.get("sources")).hasSize(1);
        assertThat(JEV.awaitRequests(1, 5_000)).isTrue();
        assertThat(JEV.requestCount()).isEqualTo(1);
        assertDegradationInLogFiles(requestId, "TIMEOUT");
    }

    /** Jev 回應不合法（型別不符）：同樣退回門檻。 */
    @Test
    void jevTypeMismatch_fallsBackToThreshold() throws Exception {
        JEV.respond(200, answerable("\"0.9\""));
        String requestId = requestId();

        JsonNode body = JSON.readTree(ask(QUESTION, null, requestId).body());

        assertThat(body.get("judgedBy").asText()).isEqualTo("THRESHOLD");
        assertDegradationInLogFiles(requestId, "TYPE_MISMATCH");
    }

    @Test
    void noResults_doesNotCallJev() throws Exception {
        kbBody = kbResults();

        JsonNode body = JSON.readTree(ask(QUESTION, null, requestId()).body());

        assertThat(body.get("judgedBy").asText()).isEqualTo("NO_RESULTS");
        assertThat(body.get("answered").asBoolean()).isFalse();
        assertThat(JEV.requestCount()).isZero();
        assertThat(MODEL_REQUESTS).isEmpty();
    }

    @Test
    void useRagFalse_doesNotCallJev() throws Exception {
        String admin = "Bearer " + TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("ADMIN")))
                .build());

        JsonNode body = JSON.readTree(ask(QUESTION, false, requestId(), admin).body());

        assertThat(body.get("judgedBy").asText()).isEqualTo("DISABLED");
        assertThat(JEV.requestCount()).isZero();
        assertThat(MODEL_REQUESTS).hasSize(1);
    }

    // ---- 輔助 ----

    /**
     * 降級事件在這個請求的 request id 下，同時寫在重要層（important.log）與一般層（general.log）：
     * 恰好一行、WARN、只有題目與失敗類型，不含問題、檢索內容、模型回答、Jev 回傳原文與金鑰。
     * 因 log 檔會跨測試累積，以每個請求唯一的 request id 與降級事件的文字挑出自己的那一行。
     * 紀錄與請求處理在同一個執行緒同步寫入，回應回來時檔案已寫入，不需要等待。
     */
    private static void assertDegradationInLogFiles(String requestId, String failureType) {
        for (String appenderName : new String[] {"IMPORTANT_FILE", "GENERAL_FILE"}) {
            String file = readLogFile(appenderName);
            // 第一個請求會順便印出 DispatcherServlet 初始化的 INFO，只看降級事件那一行
            List<String> lines = file.lines()
                    .filter(line -> line.contains(requestId) && line.contains("Jev 降級")).toList();
            assertThat(lines).as(appenderName + " 中此請求的降級事件").hasSize(1);
            assertThat(lines.get(0)).as(appenderName)
                    .contains(" WARN ", "[" + requestId + "]", "Jev 降級（問答）", "題目=answerable",
                            "失敗類型=" + failureType)
                    .doesNotContain("Q-SECRET-5501", "ANSWER-SECRET-5503", "TITLE-HIGH-5511", "TITLE-LOW-5512",
                            "CONTENT-HIGH-5521", "CONTENT-LOW-5522", RAW_MARKER, JEV_KEY, "Bearer");
        }
        // 重要層與一般層整份檔案都不含問題、檢索內容、Jev 回傳原文與金鑰
        for (String appenderName : new String[] {"IMPORTANT_FILE", "GENERAL_FILE"}) {
            assertThat(readLogFile(appenderName)).as(appenderName + " 全檔")
                    .doesNotContain("Q-SECRET-5501", "ANSWER-SECRET-5503", "CONTENT-HIGH-5521",
                            "CONTENT-LOW-5522", RAW_MARKER, JEV_KEY);
        }
    }

    @SuppressWarnings("unchecked")
    private static String readLogFile(String appenderName) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        RollingFileAppender<ILoggingEvent> appender = (RollingFileAppender<ILoggingEvent>) context
                .getLogger(Logger.ROOT_LOGGER_NAME).getAppender(appenderName);
        try {
            return Files.readString(Path.of(appender.getFile()));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** 每個請求用唯一的 request id，從累積的 log 檔中只挑出自己的紀錄（合法值：英數字、-、_，最長 64）。 */
    private static String requestId() {
        return "req-jev-" + UUID.randomUUID();
    }

    private HttpResponse<String> ask(String question, Boolean useRag, String requestId) throws Exception {
        return ask(question, useRag, requestId, TestTokens.bearer());
    }

    private HttpResponse<String> ask(String question, Boolean useRag, String requestId, String authorization)
            throws Exception {
        Map<String, Object> payload = new HashMap<>();
        payload.put("question", question);
        if (useRag != null) {
            payload.put("useRag", useRag);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/assistant/ask"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", requestId)
                .header("Authorization", authorization)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload)))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String answerable(String valueJson) {
        return "{\"answers\":{\"answerable\":{\"type\":\"noul\",\"noul\":" + valueJson + "}},"
                + "\"usage\":{\"input_tokens\":120},\"debug\":\"" + RAW_MARKER + "\"}";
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

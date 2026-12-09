package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.logging.LogMarkers;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 評估服務、轉換類別與 HTTP 客戶端串起來，對本機假伺服器（JDK 內建 HttpServer）執行（architecture.md 5.2）：
 * 不需要金鑰，不呼叫真實 Jev。證明每張工單只發一次請求、一次取得五題，失敗不重試、不丟例外，
 * 且 log 不含 title、description、Jev 回傳原文與金鑰。
 * 逾時以「伺服器卡住直到測試結束」模擬，不靠固定時間的睡眠。
 */
class JevAssessmentFlowTest {

    /** 假金鑰，只出現在測試中。 */
    private static final String FAKE_KEY = "test-fake-key";
    private static final String EVENT_ID = "3f1c2b8e-1111-4222-8333-444455556666";
    private static final String SECRET_TITLE = "SECRET-TITLE-9901";
    private static final String SECRET_DESCRIPTION = "SECRET-DESCRIPTION-9902";
    private static final String RAW_MARKER = "RAW-JEV-MARKER-9903";
    private static final TicketCreatedMessage TICKET = new TicketCreatedMessage(
            EVENT_ID, 42L, SECRET_TITLE, SECRET_DESCRIPTION, "P2", "NETWORK", "req-1");
    private static final String JEV_OK = "{\"answers\":{"
            + "\"needs_escalation\":{\"type\":\"noul\",\"noul\":0.7},"
            + "\"security_incident\":{\"type\":\"noul\",\"noul\":0.69},"
            + "\"difficulty\":{\"type\":\"score\",\"score\":2},"
            + "\"urgency\":{\"type\":\"score\",\"score\":3.005},"
            + "\"impact\":{\"type\":\"score\",\"score\":4}},"
            + "\"usage\":{\"input_tokens\":260}}";

    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicInteger redirectTargetCount = new AtomicInteger();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final CountDownLatch releaseBlockedHandlers = new CountDownLatch(1);

    private ExecutorService executor;
    private HttpServer server;
    private String baseUrl;
    private volatile int status;
    private volatile String responseBody;
    private volatile boolean blockUntilTestEnds;
    private volatile boolean redirect;
    private LogCapture logs;

    @BeforeEach
    void setUp() throws IOException {
        status = 200;
        responseBody = JEV_OK;
        executor = Executors.newCachedThreadPool();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/v1/systemone", exchange -> {
            requestCount.incrementAndGet();
            authorizations.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (blockUntilTestEnds) {
                try {
                    releaseBlockedHandlers.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            if (redirect) {
                exchange.getResponseHeaders().add("Location", baseUrl + "/elsewhere");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/elsewhere", exchange -> {
            redirectTargetCount.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        logs = new LogCapture();
    }

    @AfterEach
    void tearDown() {
        logs.close();
        releaseBlockedHandlers.countDown();
        server.stop(0);
        executor.shutdownNow();
    }

    private JevAssessmentService service(String apiKey, Duration timeout) {
        JevProperties properties = new JevProperties(apiKey, baseUrl + "/v1/systemone", timeout, 0.7, null);
        ObjectMapper objectMapper = new ObjectMapper();
        return new JevAssessmentService(properties, new JevClient(properties, objectMapper),
                new JevConverter(objectMapper));
    }

    private long degradationCount() {
        return logs.events().stream()
                .filter(e -> e.getLevel() == Level.WARN && e.getMarkerList() != null
                        && e.getMarkerList().stream().anyMatch(m -> m.contains(LogMarkers.IMPORTANT)))
                .count();
    }

    private void assertAllNull(JevAssessment result) {
        assertThat(result).isEqualTo(new JevAssessment(null, null, null, null, null));
    }

    private void assertLogsHaveNoSensitiveContent() {
        assertThat(logs.text()).doesNotContain(SECRET_TITLE, SECRET_DESCRIPTION, RAW_MARKER, FAKE_KEY, "Bearer");
    }

    /** 一次請求取得五題：請求內含 model、state 與五個題目，帶 Bearer 金鑰；結果依門檻與刻度換算。 */
    @Test
    void success_oneRequestCarriesAllFiveQuestions_andResultIsMapped() throws Exception {
        JevAssessment result = service(FAKE_KEY, Duration.ofSeconds(5)).assess(TICKET);

        assertThat(requestCount).hasValue(1);
        assertThat(authorizations).containsExactly("Bearer " + FAKE_KEY);
        JsonNode request = mapper.readTree(bodies.get(0));
        assertThat(request.get("model").asText()).isEqualTo("jev-latest");
        assertThat(request.get("state").get("title").asText()).isEqualTo(SECRET_TITLE);
        assertThat(request.get("state").get("description").asText()).isEqualTo(SECRET_DESCRIPTION);
        assertThat(request.get("state").get("priority").asText()).isEqualTo("P2");
        assertThat(request.get("state").get("category").asText()).isEqualTo("NETWORK");
        assertThat(request.get("questions").fieldNames()).toIterable().containsExactlyInAnyOrder(
                "needs_escalation", "security_incident", "difficulty", "urgency", "impact");
        // score 題帶五級的 criteria 陣列，noul 題不帶
        for (String name : List.of("difficulty", "urgency", "impact")) {
            assertThat(request.get("questions").get(name).get("criteria").isArray()).isTrue();
            assertThat(request.get("questions").get(name).get("criteria")).hasSize(5);
        }
        assertThat(request.get("questions").get("needs_escalation").has("criteria")).isFalse();
        assertThat(request.get("questions").get("security_incident").has("criteria")).isFalse();

        assertThat(result.needsEscalation()).isTrue();
        assertThat(result.securityIncident()).isFalse();
        assertThat(result.difficultyScore()).isEqualByComparingTo("3.00");
        // 原值 3.005 加 1 後以 HALF_UP 取兩位小數
        assertThat(result.urgencyScore().toPlainString()).isEqualTo("4.01");
        assertThat(result.impactScore()).isEqualByComparingTo("5.00");
        assertThat(logs.events()).isEmpty();
    }

    /** 5xx：只呼叫一次（不重試），五項為 null，每項一筆降級事件；log 不含任何敏感內容。 */
    @Test
    void serverError_isNotRetried_allNull_andLogsDegradationWithoutSensitiveContent() {
        status = 503;
        responseBody = RAW_MARKER;

        JevAssessment result = service(FAKE_KEY, Duration.ofSeconds(5)).assess(TICKET);

        assertThat(requestCount).hasValue(1);
        assertAllNull(result);
        assertThat(degradationCount()).isEqualTo(5);
        assertThat(logs.text()).contains("ticketId=42", "eventId=" + EVENT_ID, "UPSTREAM_ERROR");
        assertLogsHaveNoSensitiveContent();
    }

    /** 逾時：伺服器一直不回應，依 ai.jev.timeout 放棄；只呼叫一次，五項為 null，不丟例外。 */
    @Test
    void timeout_givesUpAfterConfiguredTimeout_noRetry_allNull() {
        blockUntilTestEnds = true;

        JevAssessment result = service(FAKE_KEY, Duration.ofMillis(300)).assess(TICKET);

        assertThat(requestCount).hasValue(1);
        assertAllNull(result);
        assertThat(degradationCount()).isEqualTo(5);
        assertThat(logs.text()).contains("TIMEOUT");
        assertLogsHaveNoSensitiveContent();
    }

    /** 200 但內容不是合法 JSON：五項為 null，失敗類型為 INVALID_RESPONSE，不記回應原文。 */
    @Test
    void invalidJsonBody_isInvalidResponse_withoutLoggingRawBody() {
        responseBody = "<html>" + RAW_MARKER + "</html>";

        JevAssessment result = service(FAKE_KEY, Duration.ofSeconds(5)).assess(TICKET);

        assertAllNull(result);
        assertThat(degradationCount()).isEqualTo(5);
        assertThat(logs.text()).contains("INVALID_RESPONSE");
        assertLogsHaveNoSensitiveContent();
    }

    /** 只有一題不合法：其餘照常，只多一筆降級事件。 */
    @Test
    void oneBadQuestion_onlyThatItemIsNull() {
        responseBody = JEV_OK.replace("\"score\":4}", "\"score\":9}");

        JevAssessment result = service(FAKE_KEY, Duration.ofSeconds(5)).assess(TICKET);

        assertThat(result.impactScore()).isNull();
        assertThat(result.difficultyScore()).isNotNull();
        assertThat(result.needsEscalation()).isTrue();
        assertThat(degradationCount()).isEqualTo(1);
        assertThat(logs.text()).contains("題目=impact", "OUT_OF_RANGE");
    }

    /** 未設定金鑰：不發出任何 HTTP 請求，五項為 null，每項一筆 NOT_CONFIGURED 降級事件。 */
    @Test
    void notConfigured_sendsNoRequestAtAll() {
        JevAssessment result = service("", Duration.ofSeconds(5)).assess(TICKET);

        assertThat(requestCount).hasValue(0);
        assertAllNull(result);
        assertThat(degradationCount()).isEqualTo(5);
        assertThat(logs.text()).contains("NOT_CONFIGURED");
        assertLogsHaveNoSensitiveContent();
    }

    /** 不跟隨 redirect：金鑰不會被帶到別處，視為上游錯誤。 */
    @Test
    void redirect_isNotFollowed() {
        redirect = true;

        JevAssessment result = service(FAKE_KEY, Duration.ofSeconds(5)).assess(TICKET);

        assertThat(requestCount).hasValue(1);
        assertThat(redirectTargetCount).hasValue(0);
        assertAllNull(result);
        assertThat(logs.text()).contains("UPSTREAM_ERROR");
    }
}

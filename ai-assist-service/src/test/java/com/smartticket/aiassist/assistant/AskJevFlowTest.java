package com.smartticket.aiassist.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.jev.FakeJevServer;
import com.smartticket.aiassist.jev.JevAnswerabilityService;
import com.smartticket.aiassist.jev.JevCallException;
import com.smartticket.aiassist.jev.JevClient;
import com.smartticket.aiassist.jev.JevConverter;
import com.smartticket.aiassist.jev.JevFailureType;
import com.smartticket.aiassist.jev.JevProperties;
import com.smartticket.aiassist.web.ApiException;
import com.smartticket.aiassist.web.RequestIdValve;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.HttpStatus;

/**
 * Jev (c) 問答把關（architecture.md 5.4、5.1）：問答流程、轉換類別、HTTP 客戶端串起來，
 * 對本機假 Jev（JDK HttpServer）執行；kb-service 與模型以假物件替代。不連外、不需要金鑰。
 * 逾時以「假伺服器卡住直到測試結束」模擬，不靠固定睡眠決定成敗。
 */
class AskJevFlowTest {

    /** 假金鑰，只出現在測試中。 */
    private static final String FAKE_KEY = "test-fake-key";
    private static final String TOKEN = "test-access-token";
    private static final String REQUEST_ID = "req-flow-1";
    private static final String QUESTION = "Q-SECRET-4401 VPN 連不上怎麼辦？";
    private static final String MODEL_ANSWER = "ANSWER-SECRET-4402";
    private static final String RAW_MARKER = "RAW-JEV-MARKER-4403";
    private static final String NO_ANSWER = "知識庫中找不到相關內容，建議建立工單由工程師協助。";

    private static final String TITLE_HIGH = "TITLE-HIGH-4411";
    private static final String TITLE_MID = "TITLE-MID-4412";
    private static final String TITLE_LOW = "TITLE-LOW-4413";
    private static final String CONTENT_HIGH = "CONTENT-HIGH-4421";
    private static final String CONTENT_MID = "CONTENT-MID-4422";
    private static final String CONTENT_LOW = "CONTENT-LOW-4423";
    private static final SearchHit HIGH = new SearchHit("ARTICLE", 12, TITLE_HIGH, CONTENT_HIGH, 0.9);
    private static final SearchHit MID = new SearchHit("TICKET", 7, TITLE_MID, CONTENT_MID, 0.5);
    /** 低於相關度門檻 0.4：Jev 判斷可回答時仍要交給模型（證明沒有再套門檻）。 */
    private static final SearchHit LOW = new SearchHit("ARTICLE", 3, TITLE_LOW, CONTENT_LOW, 0.2);
    /** kb-service 回傳順序刻意打亂，排序由問答流程負責。 */
    private static final List<SearchHit> HITS = List.of(MID, LOW, HIGH);

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static FakeJevServer jev;

    private final ChatModel chatModel = mock(ChatModel.class);
    private final KbSearchClient kb = mock(KbSearchClient.class);
    private AskService service;
    private RootLogCapture logs;

    @BeforeAll
    static void startJev() {
        jev = FakeJevServer.start();
    }

    @AfterAll
    static void stopJev() {
        jev.close();
    }

    @BeforeEach
    void setUp() {
        jev.reset();
        logs = new RootLogCapture();
        MDC.put(RequestIdValve.MDC_KEY, REQUEST_ID);
        when(kb.search(eq(QUESTION), anyInt(), eq(TOKEN), any())).thenReturn(HITS);
        when(chatModel.call(any(Prompt.class))).thenReturn(reply(MODEL_ANSWER));
        jev.respond(200, answerable("0.9"));
    }

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdown();
        }
        logs.close();
        MDC.clear();
        jev.reset();
    }

    // ---- 測試輔助 ----

    private AskService service(String apiKey, Duration askTimeout, String url) {
        JevProperties properties = new JevProperties(apiKey, url, Duration.ofSeconds(10), askTimeout, 0.7,
                "jev-test-model");
        JevAnswerabilityService answerability = new JevAnswerabilityService(properties,
                new JevClient(properties, MAPPER), new JevConverter(MAPPER));
        return create(answerability);
    }

    private AskService service(String apiKey, Duration askTimeout) {
        return service(apiKey, askTimeout, jev.url());
    }

    private AskService service() {
        return service(FAKE_KEY, Duration.ofSeconds(5));
    }

    private AskService create(JevAnswerabilityService answerability) {
        service = new AskService(chatModel, kb,
                new RagProperties(4, 0.4, Duration.ofSeconds(5), null, null, null), answerability);
        return service;
    }

    private AskReply ask(AskService target) {
        return target.ask(QUESTION, true, TOKEN);
    }

    private static ChatResponse reply(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static String answerable(String valueJson) {
        return "{\"answers\":{\"answerable\":{\"type\":\"noul\",\"noul\":" + valueJson + "}},"
                + "\"usage\":{\"input_tokens\":120},\"debug\":\"" + RAW_MARKER + "\"}";
    }

    /** 交給模型的完整 prompt（system 與 user 訊息）。 */
    private String modelPrompt() {
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, times(1)).call(prompt.capture());
        return prompt.getValue().getInstructions().stream().map(Message::getText)
                .collect(Collectors.joining("\n"));
    }

    private void assertModelNotCalled() {
        verify(chatModel, never()).call(any(Prompt.class));
    }

    private List<ILoggingEvent> degradations() {
        return logs.importantEvents();
    }

    private void assertOneDegradation(JevFailureType type) {
        assertThat(degradations()).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                    .isEqualTo("Jev 降級（問答）：題目=answerable 失敗類型=" + type.name());
            assertThat(event.getMDCPropertyMap()).containsEntry(RequestIdValve.MDC_KEY, REQUEST_ID);
        });
    }

    private void assertLogsHaveNoSensitiveContent() {
        assertThat(logs.text()).doesNotContain(QUESTION, "Q-SECRET-4401", MODEL_ANSWER, RAW_MARKER,
                TITLE_HIGH, TITLE_MID, TITLE_LOW, CONTENT_HIGH, CONTENT_MID, CONTENT_LOW,
                FAKE_KEY, "Bearer", TOKEN);
    }

    /** 失敗退回相關度門檻：回 THRESHOLD，只有 score ≥ 0.4 的結果進模型與來源，記一筆降級事件，且 Jev 沒有被重試。 */
    private void assertFellBackToThreshold(AskReply reply, JevFailureType type, int expectedJevRequests) {
        assertThat(reply.answered()).isTrue();
        assertThat(reply.answer()).isEqualTo(MODEL_ANSWER);
        assertThat(reply.judgedBy()).isEqualTo(JudgedBy.THRESHOLD);
        assertThat(reply.sources()).extracting(AskReply.Source::sourceId).containsExactly(12L, 7L);
        assertThat(reply.sources()).extracting(AskReply.Source::score).containsExactly(0.9, 0.5);
        assertThat(modelPrompt()).contains(CONTENT_HIGH, CONTENT_MID).doesNotContain(CONTENT_LOW);
        assertOneDegradation(type);
        assertThat(jev.requestCount()).as("Jev 請求數（不重試）").isEqualTo(expectedJevRequests);
        assertLogsHaveNoSensitiveContent();
    }

    // ---- Jev 判斷成功 ----

    /** 可回答（含恰好 0.7）：全部 Top-K 交給模型並列為來源，包括低於 0.4 的那一筆；judgedBy 為 JEV。 */
    @ParameterizedTest
    @CsvSource({"0.9", "0.7", "0.700", "0.7000001", "1", "1.0"})
    void answerable_handsAllTopKToModelAndListsThemAsSources(String probability) {
        jev.respond(200, answerable(probability));

        AskReply reply = ask(service());

        assertThat(reply.answered()).isTrue();
        assertThat(reply.answer()).isEqualTo(MODEL_ANSWER);
        assertThat(reply.judgedBy()).isEqualTo(JudgedBy.JEV);
        // 依 score 由高到低，包含低於相關度門檻 0.4 的那一筆
        assertThat(reply.sources()).extracting(AskReply.Source::sourceId).containsExactly(12L, 7L, 3L);
        assertThat(reply.sources()).extracting(AskReply.Source::sourceType)
                .containsExactly("ARTICLE", "TICKET", "ARTICLE");
        assertThat(reply.sources()).extracting(AskReply.Source::title)
                .containsExactly(TITLE_HIGH, TITLE_MID, TITLE_LOW);
        assertThat(reply.sources()).extracting(AskReply.Source::score).containsExactly(0.9, 0.5, 0.2);
        String prompt = modelPrompt();
        assertThat(prompt).contains(CONTENT_HIGH, CONTENT_MID, CONTENT_LOW, TITLE_LOW);
        assertThat(prompt.indexOf(CONTENT_HIGH)).isLessThan(prompt.indexOf(CONTENT_MID));
        assertThat(prompt.indexOf(CONTENT_MID)).isLessThan(prompt.indexOf(CONTENT_LOW));

        assertThat(jev.requestCount()).isEqualTo(1);
        verify(kb, times(1)).search(eq(QUESTION), eq(4), eq(TOKEN), eq(REQUEST_ID));
        assertThat(degradations()).isEmpty();
        assertLogsHaveNoSensitiveContent();
    }

    /** 同一來源的兩段只列一次（取分數較高者），仍是全部結果交給模型。 */
    @Test
    void answerable_sameSourceIsListedOnce_butAllChunksGoToTheModel() {
        when(kb.search(eq(QUESTION), anyInt(), eq(TOKEN), any())).thenReturn(List.of(
                new SearchHit("ARTICLE", 12, TITLE_HIGH, "CHUNK-LOW-SCORE", 0.1),
                new SearchHit("ARTICLE", 12, TITLE_HIGH, "CHUNK-HIGH-SCORE", 0.3)));

        AskReply reply = ask(service());

        assertThat(reply.judgedBy()).isEqualTo(JudgedBy.JEV);
        assertThat(reply.sources()).singleElement().satisfies(source -> {
            assertThat(source.sourceId()).isEqualTo(12L);
            assertThat(source.score()).isEqualTo(0.3);
        });
        assertThat(modelPrompt()).contains("CHUNK-LOW-SCORE", "CHUNK-HIGH-SCORE");
    }

    /** 不可回答（0.69 等）：固定的找不到文字、sources 為空、judgedBy 為 JEV，不呼叫模型。 */
    @ParameterizedTest
    @CsvSource({"0.69", "0.6999999", "0.5", "0", "0.0"})
    void notAnswerable_returnsFixedTextWithoutCallingModel(String probability) {
        jev.respond(200, answerable(probability));

        AskReply reply = ask(service());

        assertThat(reply.answered()).isFalse();
        assertThat(reply.answer()).isEqualTo(NO_ANSWER);
        assertThat(reply.sources()).isEmpty();
        assertThat(reply.judgedBy()).isEqualTo(JudgedBy.JEV);
        assertModelNotCalled();
        assertThat(jev.requestCount()).isEqualTo(1);
        assertThat(degradations()).isEmpty();
        assertLogsHaveNoSensitiveContent();
    }

    // ---- Jev 失敗：退回相關度門檻 ----

    @Test
    void notConfigured_sendsNoRequest_andFallsBackToThreshold() {
        AskReply reply = ask(service("", Duration.ofSeconds(5)));

        assertFellBackToThreshold(reply, JevFailureType.NOT_CONFIGURED, 0);
    }

    @Test
    void blankKey_isTreatedAsNotConfigured() {
        AskReply reply = ask(service("   ", Duration.ofSeconds(5)));

        assertFellBackToThreshold(reply, JevFailureType.NOT_CONFIGURED, 0);
    }

    @Test
    void timeout_fallsBackToThreshold_withoutRetry() {
        jev.blockRequests();

        long start = System.nanoTime();
        AskReply reply = ask(service(FAKE_KEY, Duration.ofMillis(300)));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        // 用戶端放棄時，伺服器可能還沒處理完該請求：先等它到達，再確認只有一個
        assertThat(jev.awaitRequests(1, 5_000)).isTrue();
        assertFellBackToThreshold(reply, JevFailureType.TIMEOUT, 1);
        // 用的是 ask-timeout（300 毫秒），不是 (b) 的 timeout（此測試設為 10 秒）；上限寬鬆，不靠精確計時
        assertThat(elapsed).as("逾時以 ask-timeout 計").isLessThan(Duration.ofSeconds(8));
    }

    @Test
    void upstreamServerError_fallsBackToThreshold_withoutRetry() {
        jev.respond(503, RAW_MARKER);

        assertFellBackToThreshold(ask(service()), JevFailureType.UPSTREAM_ERROR, 1);
    }

    @Test
    void upstreamClientError_fallsBackToThreshold() {
        jev.respond(401, "{\"error\":\"" + RAW_MARKER + "\"}");

        assertFellBackToThreshold(ask(service()), JevFailureType.UPSTREAM_ERROR, 1);
    }

    @Test
    void redirect_isNotFollowed_andFallsBackToThreshold() {
        jev.redirectRequests();

        AskReply reply = ask(service());

        assertFellBackToThreshold(reply, JevFailureType.UPSTREAM_ERROR, 1);
        assertThat(jev.redirectTargetCount()).isZero();
    }

    @Test
    void responseNotJson_fallsBackToThreshold() {
        jev.respond(200, "<html>" + RAW_MARKER + "</html>");

        assertFellBackToThreshold(ask(service()), JevFailureType.INVALID_RESPONSE, 1);
    }

    @Test
    void answersNotAnObject_fallsBackToThreshold() {
        jev.respond(200, "{\"answers\":\"" + RAW_MARKER + "\"}");

        assertFellBackToThreshold(ask(service()), JevFailureType.INVALID_RESPONSE, 1);
    }

    @Test
    void answerableMissing_fallsBackToThreshold() {
        jev.respond(200, "{\"answers\":{\"other\":{\"type\":\"noul\",\"noul\":0.9}},\"debug\":\"" + RAW_MARKER + "\"}");

        assertFellBackToThreshold(ask(service()), JevFailureType.MISSING, 1);
    }

    @Test
    void answerableTypeMismatch_fallsBackToThreshold() {
        jev.respond(200, answerable("\"0.9\""));

        assertFellBackToThreshold(ask(service()), JevFailureType.TYPE_MISMATCH, 1);
    }

    @Test
    void answerableOutOfRange_fallsBackToThreshold() {
        jev.respond(200, answerable("1.5"));

        assertFellBackToThreshold(ask(service()), JevFailureType.OUT_OF_RANGE, 1);
    }

    @Test
    void answerableNegative_fallsBackToThreshold() {
        jev.respond(200, answerable("-0.1"));

        assertFellBackToThreshold(ask(service()), JevFailureType.OUT_OF_RANGE, 1);
    }

    @Test
    void connectionRefused_fallsBackToThreshold() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            closedPort = socket.getLocalPort();
        }

        AskReply reply = ask(service(FAKE_KEY, Duration.ofSeconds(5), "http://127.0.0.1:" + closedPort + "/v1/systemone"));

        assertFellBackToThreshold(reply, JevFailureType.CALL_ERROR, 0);
    }

    /** Jev 客戶端丟出任何非預期的 RuntimeException：同樣退回門檻，不得讓問答回錯誤。 */
    @Test
    void unexpectedRuntimeException_fallsBackToThreshold() {
        JevClient failing = mock(JevClient.class);
        when(failing.call(any(), any())).thenThrow(new IllegalStateException("boom " + QUESTION + " " + FAKE_KEY));
        JevProperties properties = new JevProperties(FAKE_KEY, jev.url(), null, Duration.ofSeconds(5), 0.7, null);

        AskReply reply = ask(create(new JevAnswerabilityService(properties, failing, new JevConverter(MAPPER))));

        assertFellBackToThreshold(reply, JevFailureType.CALL_ERROR, 0);
        assertThat(logs.text()).doesNotContain("boom");
    }

    @Test
    void clientCallException_fallsBackToThreshold() {
        JevClient failing = mock(JevClient.class);
        when(failing.call(any(), any())).thenThrow(new JevCallException(JevFailureType.TIMEOUT));
        JevProperties properties = new JevProperties(FAKE_KEY, jev.url(), null, Duration.ofSeconds(5), 0.7, null);

        AskReply reply = ask(create(new JevAnswerabilityService(properties, failing, new JevConverter(MAPPER))));

        assertFellBackToThreshold(reply, JevFailureType.TIMEOUT, 0);
        verify(failing, times(1)).call(any(), any());
    }

    /** 退回門檻後全部不到 0.4：回找不到（THRESHOLD），不呼叫模型，仍記一筆降級事件。 */
    @Test
    void fallback_allBelowThreshold_returnsNotAnsweredWithoutCallingModel() {
        when(kb.search(eq(QUESTION), anyInt(), eq(TOKEN), any())).thenReturn(List.of(
                new SearchHit("ARTICLE", 1, TITLE_LOW, CONTENT_LOW, 0.39),
                new SearchHit("ARTICLE", 2, TITLE_MID, CONTENT_MID, 0.1)));
        jev.respond(500, "x");

        AskReply reply = ask(service());

        assertThat(reply.answered()).isFalse();
        assertThat(reply.answer()).isEqualTo(NO_ANSWER);
        assertThat(reply.sources()).isEmpty();
        assertThat(reply.judgedBy()).isEqualTo(JudgedBy.THRESHOLD);
        assertModelNotCalled();
        assertOneDegradation(JevFailureType.UPSTREAM_ERROR);
        assertThat(jev.requestCount()).isEqualTo(1);
    }

    /** 退回門檻時的邊界與既有行為不變：score 恰為 0.4 保留，來源依 score 排序。 */
    @Test
    void fallback_scoreExactlyAtThresholdIsKept_sortedByScore() {
        when(kb.search(eq(QUESTION), anyInt(), eq(TOKEN), any())).thenReturn(List.of(
                new SearchHit("ARTICLE", 1, TITLE_LOW, CONTENT_LOW, 0.4),
                new SearchHit("ARTICLE", 2, TITLE_HIGH, CONTENT_HIGH, 0.8),
                new SearchHit("ARTICLE", 3, TITLE_MID, CONTENT_MID, 0.399)));
        jev.respond(200, "not json");

        AskReply reply = ask(service());

        assertThat(reply.judgedBy()).isEqualTo(JudgedBy.THRESHOLD);
        assertThat(reply.sources()).extracting(AskReply.Source::sourceId).containsExactly(2L, 1L);
        assertThat(modelPrompt()).contains(CONTENT_HIGH, CONTENT_LOW).doesNotContain(CONTENT_MID);
    }

    // ---- 不呼叫 Jev 的情況 ----

    @Test
    void noResults_doesNotCallJevOrModel() {
        when(kb.search(eq(QUESTION), anyInt(), eq(TOKEN), any())).thenReturn(List.of());

        AskReply reply = ask(service());

        assertThat(reply.answered()).isFalse();
        assertThat(reply.answer()).isEqualTo(NO_ANSWER);
        assertThat(reply.sources()).isEmpty();
        assertThat(reply.judgedBy()).isEqualTo(JudgedBy.NO_RESULTS);
        assertThat(jev.requestCount()).isZero();
        assertModelNotCalled();
        assertThat(degradations()).isEmpty();
    }

    @Test
    void useRagFalse_doesNotRetrieveOrCallJev() {
        AskReply reply = service().ask(QUESTION, false, TOKEN);

        assertThat(reply.answered()).isTrue();
        assertThat(reply.answer()).isEqualTo(MODEL_ANSWER);
        assertThat(reply.sources()).isEmpty();
        assertThat(reply.judgedBy()).isEqualTo(JudgedBy.DISABLED);
        assertThat(jev.requestCount()).isZero();
        verify(kb, never()).search(anyString(), anyInt(), anyString(), any());
        assertThat(degradations()).isEmpty();
    }

    /** kb-service 失敗照舊回錯誤，不呼叫 Jev。 */
    @Test
    void kbFailure_isStillAnError_andJevIsNotCalled() {
        when(kb.search(eq(QUESTION), anyInt(), eq(TOKEN), any())).thenThrow(
                new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "KB_SERVICE_UNAVAILABLE", "x"));

        assertThatThrownBy(() -> ask(service())).isInstanceOfSatisfying(ApiException.class,
                ex -> assertThat(ex.code()).isEqualTo("KB_SERVICE_UNAVAILABLE"));

        assertThat(jev.requestCount()).isZero();
    }

    /** Jev 判斷可回答，但模型失敗：錯誤碼與以前相同（503 AI_UNAVAILABLE）。 */
    @Test
    void modelFailureAfterJevAnswerable_isStillAiUnavailable() {
        when(chatModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("model down"));

        assertThatThrownBy(() -> ask(service())).isInstanceOfSatisfying(ApiException.class, ex -> {
            assertThat(ex.code()).isEqualTo("AI_UNAVAILABLE");
            assertThat(ex.status().value()).isEqualTo(503);
        });
        assertThat(jev.requestCount()).isEqualTo(1);
    }

    // ---- 請求內容 ----

    /** 假 Jev 收到的請求：只有一次、Bearer 金鑰、設定的模型、只有 answerable（noul）、state 含問題與全部結果。 */
    @Test
    void request_hasBearerKey_model_onlyAnswerableQuestion_andFullTopKState() throws Exception {
        ask(service());

        assertThat(jev.requestCount()).isEqualTo(1);
        FakeJevServer.Received received = jev.requests().get(0);
        assertThat(received.method()).isEqualTo("POST");
        assertThat(received.authorization()).isEqualTo("Bearer " + FAKE_KEY);
        assertThat(received.contentType()).startsWith("application/json");
        JsonNode request = MAPPER.readTree(received.body());
        assertThat(request.get("model").asText()).isEqualTo("jev-test-model");
        assertThat(request.get("questions").fieldNames()).toIterable().containsExactly("answerable");
        assertThat(request.at("/questions/answerable/type").asText()).isEqualTo("noul");
        assertThat(request.at("/questions/answerable/instructions").asText())
                .isEqualTo("以下檢索到的內容是否足以回答這個問題");
        assertThat(request.at("/state/question").asText()).isEqualTo(QUESTION);
        JsonNode results = request.at("/state/results");
        assertThat(results).hasSize(3);
        assertThat(results).extracting(node -> node.get("sourceId").asLong()).containsExactly(12L, 7L, 3L);
        assertThat(results).extracting(node -> node.get("sourceType").asText())
                .containsExactly("ARTICLE", "TICKET", "ARTICLE");
        assertThat(results).extracting(node -> node.get("title").asText())
                .containsExactly(TITLE_HIGH, TITLE_MID, TITLE_LOW);
        assertThat(results).extracting(node -> node.get("content").asText())
                .containsExactly(CONTENT_HIGH, CONTENT_MID, CONTENT_LOW);
        // 不含相關度分數、使用者 Token；Jev 金鑰只出現在 Authorization header（上方已斷言），請求 body 不得帶入
        assertThat(received.body()).doesNotContain(TOKEN).doesNotContain("score").doesNotContain(FAKE_KEY);
    }

    /** 超過 500 字的內容送給 Jev 時截成 500 字，500 字以內不變，非 BMP 字元不被切壞；交給模型的 prompt 仍是完整內容。 */
    @Test
    void request_contentIsCappedAt500_whileTheModelPromptKeepsTheFullContent() throws Exception {
        String emoji = "😀";
        String longContent = "x".repeat(600);
        String exact500 = "y".repeat(500);
        String splitsPair = "z".repeat(499) + emoji + "tail";
        String shortContent = "short-content";
        when(kb.search(eq(QUESTION), anyInt(), eq(TOKEN), any())).thenReturn(List.of(
                new SearchHit("ARTICLE", 1, "t1", longContent, 0.9),
                new SearchHit("ARTICLE", 2, "t2", exact500, 0.8),
                new SearchHit("ARTICLE", 3, "t3", splitsPair, 0.7),
                new SearchHit("ARTICLE", 4, "t4", shortContent, 0.6)));

        ask(service());

        JsonNode results = MAPPER.readTree(jev.requests().get(0).body()).at("/state/results");
        assertThat(results.get(0).get("content").asText()).isEqualTo("x".repeat(500));
        assertThat(results.get(1).get("content").asText()).isEqualTo(exact500);
        assertThat(results.get(2).get("content").asText()).isEqualTo("z".repeat(499) + emoji);
        assertThat(results.get(3).get("content").asText()).isEqualTo(shortContent);
        // 模型拿到的是完整內容
        assertThat(modelPrompt()).contains(longContent, exact500, splitsPair, shortContent);
    }

    /**
     * 失敗時也只送一次（不重試）：5xx 與逾時各確認一次請求數。逾時那一次用 300 毫秒的短逾時，
     * 不睡滿預設逾時；不靠固定睡眠，以 awaitRequests 等請求抵達再斷言。
     */
    @Test
    void failure_isNeverRetried() {
        jev.respond(500, "x");

        ask(service());

        assertThat(jev.requestCount()).isEqualTo(1);

        // 逾時：回復假 Jev 並清除記錄，改為卡住不回應，再以短逾時呼叫一次
        jev.reset();
        jev.blockRequests();

        ask(service(FAKE_KEY, Duration.ofMillis(300)));

        assertThat(jev.awaitRequests(1, 5_000)).isTrue();
        assertThat(jev.requestCount()).isEqualTo(1);
    }

    // ---- log ----

    /** 成功路徑與失敗路徑的 log 都不含問題、檢索內容、模型回答、Jev 回傳原文與金鑰。 */
    @Test
    void logs_neverContainSensitiveContent_onSuccessAndFailure() {
        jev.respond(200, answerable("0.9"));
        ask(service());
        jev.respond(200, answerable("0.1"));
        ask(service());
        jev.respond(200, answerable("\"" + RAW_MARKER + "\""));
        ask(service());
        jev.respond(500, RAW_MARKER);
        ask(service());

        assertLogsHaveNoSensitiveContent();
        assertThat(degradations()).hasSize(2);
    }
}

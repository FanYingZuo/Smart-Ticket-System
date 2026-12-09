package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.jev.JevAnswerabilityService.Verdict;
import com.smartticket.aiassist.logging.LogMarkers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

/**
 * 問答把關的業務規則（architecture.md 5.4）：門檻（含等號）、降級事件、未設定金鑰、不重試、log 內容。
 * Jev 本身以假物件替代；HTTP 行為見 {@code AskJevFlowTest}。
 */
class JevAnswerabilityServiceTest {

    private static final Duration ASK_TIMEOUT = Duration.ofSeconds(3);
    private static final String QUESTION = "SECRET-QUESTION-6601";
    private static final List<JevEvidence> EVIDENCES = List.of(
            new JevEvidence("ARTICLE", 12L, "SECRET-TITLE-6602", "SECRET-CONTENT-6603"));
    private static final String RAW_MARKER = "RAW-JEV-MARKER-6604";

    private final JevClient client = mock(JevClient.class);
    private final JevConverter converter = new JevConverter(new ObjectMapper());
    private LogCapture logs;

    @BeforeEach
    void setUp() {
        logs = new LogCapture();
    }

    @AfterEach
    void tearDown() {
        logs.close();
    }

    private JevAnswerabilityService service(String apiKey, double threshold) {
        return new JevAnswerabilityService(
                new JevProperties(apiKey, null, null, ASK_TIMEOUT, threshold, "jev-test-model"), client, converter);
    }

    private JevAnswerabilityService service(String apiKey) {
        return service(apiKey, 0.7);
    }

    private static byte[] answerable(String value) {
        return ("{\"answers\":{\"answerable\":{\"type\":\"noul\",\"noul\":" + value + "}},"
                + "\"usage\":{\"input_tokens\":120}}").getBytes(StandardCharsets.UTF_8);
    }

    private List<ILoggingEvent> degradations() {
        return logs.events().stream().filter(e -> e.getMarkerList() != null
                && e.getMarkerList().stream().anyMatch(m -> m.contains(LogMarkers.IMPORTANT))).toList();
    }

    /** 門檻 0.7 含等號：恰好 0.7 為可回答，略低於為不可回答（以 BigDecimal 比較，不受浮點誤差影響）。 */
    @ParameterizedTest
    @CsvSource({"0.9,ANSWERABLE", "0.7,ANSWERABLE", "0.700,ANSWERABLE", "0.7000001,ANSWERABLE", "1,ANSWERABLE",
            "0.69,NOT_ANSWERABLE", "0.6999999,NOT_ANSWERABLE", "0,NOT_ANSWERABLE", "0.0,NOT_ANSWERABLE"})
    void thresholdIsInclusiveAtPointSeven(String probability, Verdict expected) {
        when(client.call(any(), any())).thenReturn(answerable(probability));

        assertThat(service("test-fake-key").judge(QUESTION, EVIDENCES)).isEqualTo(expected);
        assertThat(logs.events()).isEmpty();
    }

    /** 門檻來自 ai.jev.threshold（與 (b) 共用），不是寫死的 0.7。 */
    @Test
    void thresholdComesFromProperties() {
        when(client.call(any(), any())).thenReturn(answerable("0.8"));

        assertThat(service("test-fake-key", 0.85).judge(QUESTION, EVIDENCES)).isEqualTo(Verdict.NOT_ANSWERABLE);
        assertThat(service("test-fake-key", 0.8).judge(QUESTION, EVIDENCES)).isEqualTo(Verdict.ANSWERABLE);
    }

    /** 以 ask-timeout 呼叫，且每次判斷只呼叫一次（不用 (b) 的單參數寫法，也不重試）。 */
    @Test
    void callsJevOnceWithAskTimeout() {
        when(client.call(any(), any())).thenReturn(answerable("0.9"));

        service("test-fake-key").judge(QUESTION, EVIDENCES);

        verify(client, times(1)).call(any(), eq(ASK_TIMEOUT));
        verify(client, never()).call(any());
    }

    @Test
    void notConfigured_doesNotCallJev_andLogsOneDegradation() {
        Verdict verdict = service("").judge(QUESTION, EVIDENCES);

        assertThat(verdict).isEqualTo(Verdict.UNAVAILABLE);
        verify(client, never()).call(any(), any());
        verify(client, never()).call(any());
        assertThat(degradations()).hasSize(1);
        assertThat(logs.text()).contains("題目=answerable", "失敗類型=NOT_CONFIGURED");
    }

    @Test
    void blankKey_isTreatedAsNotConfigured() {
        assertThat(service("   ").judge(QUESTION, EVIDENCES)).isEqualTo(Verdict.UNAVAILABLE);

        verify(client, never()).call(any(), any());
    }

    @ParameterizedTest
    @EnumSource(value = JevFailureType.class,
            names = {"TIMEOUT", "UPSTREAM_ERROR", "CALL_ERROR"})
    void callFailure_isUnavailable_noRetry_andOneDegradation(JevFailureType type) {
        when(client.call(any(), any())).thenThrow(new JevCallException(type));

        Verdict verdict = service("test-fake-key").judge(QUESTION, EVIDENCES);

        assertThat(verdict).isEqualTo(Verdict.UNAVAILABLE);
        verify(client, times(1)).call(any(), any());
        assertThat(degradations()).hasSize(1);
        assertThat(logs.text()).contains("題目=answerable", "失敗類型=" + type.name());
    }

    @Test
    void unexpectedException_isCallError_andItsMessageIsNotLogged() {
        when(client.call(any(), any())).thenThrow(new IllegalStateException("boom " + QUESTION + " Bearer test-fake-key"));

        Verdict verdict = service("test-fake-key").judge(QUESTION, EVIDENCES);

        assertThat(verdict).isEqualTo(Verdict.UNAVAILABLE);
        assertThat(degradations()).hasSize(1);
        assertThat(logs.text()).contains("失敗類型=CALL_ERROR").doesNotContain("boom", QUESTION, "test-fake-key");
        assertThat(logs.events()).allSatisfy(event -> assertThat(event.getThrowableProxy()).isNull());
    }

    @Test
    void invalidResponses_areUnavailable_withMatchingFailureType() {
        JevAnswerabilityService service = service("test-fake-key");

        when(client.call(any(), any())).thenReturn("<html>502</html>".getBytes(StandardCharsets.UTF_8));
        assertThat(service.judge(QUESTION, EVIDENCES)).isEqualTo(Verdict.UNAVAILABLE);

        when(client.call(any(), any())).thenReturn("{\"answers\":{}}".getBytes(StandardCharsets.UTF_8));
        assertThat(service.judge(QUESTION, EVIDENCES)).isEqualTo(Verdict.UNAVAILABLE);

        when(client.call(any(), any())).thenReturn(answerable("\"0.9\""));
        assertThat(service.judge(QUESTION, EVIDENCES)).isEqualTo(Verdict.UNAVAILABLE);

        when(client.call(any(), any())).thenReturn(answerable("1.5"));
        assertThat(service.judge(QUESTION, EVIDENCES)).isEqualTo(Verdict.UNAVAILABLE);

        assertThat(degradations()).hasSize(4);
        assertThat(logs.events().stream().map(ILoggingEvent::getFormattedMessage).toList()).containsExactly(
                "Jev 降級（問答）：題目=answerable 失敗類型=INVALID_RESPONSE",
                "Jev 降級（問答）：題目=answerable 失敗類型=MISSING",
                "Jev 降級（問答）：題目=answerable 失敗類型=TYPE_MISMATCH",
                "Jev 降級（問答）：題目=answerable 失敗類型=OUT_OF_RANGE");
    }

    @Test
    void degradationEvent_isWarnWithImportantMarker_andContainsOnlyQuestionCodeAndFailureType() {
        when(client.call(any(), any())).thenThrow(new JevCallException(JevFailureType.UPSTREAM_ERROR));

        service("test-fake-key").judge(QUESTION, EVIDENCES);

        assertThat(logs.events()).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getMarkerList()).anyMatch(m -> m.contains(LogMarkers.IMPORTANT));
            assertThat(event.getFormattedMessage())
                    .isEqualTo("Jev 降級（問答）：題目=answerable 失敗類型=UPSTREAM_ERROR");
        });
    }

    /** 成功與失敗路徑的 log 都不含問題、檢索內容（標題與內容）、Jev 回傳原文與金鑰。 */
    @Test
    void logs_neverContainQuestionEvidenceRawResponseOrKey() {
        when(client.call(any(), any()))
                .thenReturn(("{\"answers\":{\"answerable\":{\"type\":\"noul\",\"noul\":0.9}},\"debug\":\""
                        + RAW_MARKER + "\"}").getBytes(StandardCharsets.UTF_8))
                .thenReturn(("{\"answers\":{\"answerable\":{\"type\":\"noul\",\"noul\":\"" + RAW_MARKER + "\"}}}")
                        .getBytes(StandardCharsets.UTF_8))
                .thenThrow(new JevCallException(JevFailureType.TIMEOUT));
        JevAnswerabilityService service = service("test-fake-key");

        service.judge(QUESTION, EVIDENCES);
        service.judge(QUESTION, EVIDENCES);
        service.judge(QUESTION, EVIDENCES);

        assertThat(logs.text()).contains("TYPE_MISMATCH", "TIMEOUT").doesNotContain(
                QUESTION, "SECRET-TITLE-6602", "SECRET-CONTENT-6603", RAW_MARKER, "test-fake-key", "Bearer");
    }

    /** 送給 Jev 的請求用設定的模型名稱與 answerable 題目；請求內容由轉換類別決定。 */
    @Test
    void request_usesConfiguredModelAndAnswerableQuestion() {
        when(client.call(any(), any())).thenReturn(answerable("0.9"));

        service("test-fake-key").judge(QUESTION, EVIDENCES);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> request = ArgumentCaptor.forClass(Map.class);
        verify(client).call(request.capture(), eq(ASK_TIMEOUT));
        assertThat(request.getValue()).containsEntry("model", "jev-test-model");
        assertThat(String.valueOf(request.getValue().get("questions"))).contains("answerable");
    }
}

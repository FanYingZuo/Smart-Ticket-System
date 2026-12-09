package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.logging.LogMarkers;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Jev 判斷的業務規則（architecture.md 5.2、5.3、6.3）：門檻、降級、未設定金鑰、呼叫失敗與 log 內容。
 * Jev 本身以假物件替代。
 */
class JevAssessmentServiceTest {

    private static final String EVENT_ID = "3f1c2b8e-1111-4222-8333-444455556666";
    private static final String SECRET_TITLE = "SECRET-TITLE-7731";
    private static final String SECRET_DESCRIPTION = "SECRET-DESCRIPTION-7732";
    private static final String RAW_MARKER = "RAW-JEV-MARKER-7733";
    private static final TicketCreatedMessage TICKET = new TicketCreatedMessage(
            EVENT_ID, 42L, SECRET_TITLE, SECRET_DESCRIPTION, "P2", "NETWORK", "req-1");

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

    private JevAssessmentService service(String apiKey) {
        return new JevAssessmentService(new JevProperties(apiKey, null, null, 0.7, null), client, converter);
    }

    private static byte[] body(String needs, String security, String difficulty, String urgency, String impact) {
        String json = "{\"answers\":{"
                + "\"needs_escalation\":{\"type\":\"noul\",\"noul\":" + needs + "},"
                + "\"security_incident\":{\"type\":\"noul\",\"noul\":" + security + "},"
                + "\"difficulty\":{\"type\":\"score\",\"score\":" + difficulty + "},"
                + "\"urgency\":{\"type\":\"score\",\"score\":" + urgency + "},"
                + "\"impact\":{\"type\":\"score\",\"score\":" + impact + "}},"
                + "\"usage\":{\"input_tokens\":260}}";
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private long degradationCount() {
        return logs.events().stream().filter(e -> e.getMarkerList() != null
                && e.getMarkerList().stream().anyMatch(m -> m.contains(LogMarkers.IMPORTANT))).count();
    }

    @Test
    void normalResult_mapsNoulByThresholdAndKeepsScores() {
        when(client.call(any())).thenReturn(body("0.12", "0.81", "2", "3", "1"));

        JevAssessment result = service("test-fake-key").assess(TICKET);

        assertThat(result.needsEscalation()).isFalse();
        assertThat(result.securityIncident()).isTrue();
        assertThat(result.difficultyScore()).isEqualByComparingTo("3.00");
        assertThat(result.urgencyScore()).isEqualByComparingTo("4.00");
        assertThat(result.impactScore()).isEqualByComparingTo("2.00");
        assertThat(logs.events()).isEmpty();
    }

    /** 門檻 0.7：恰好 0.7 為 true，略低於 0.7 為 false（以 BigDecimal 比較，不受浮點誤差影響）。 */
    @ParameterizedTest
    @CsvSource({"0.7,true", "0.69,false", "0.6999999,false", "0.7000001,true", "0,false", "1,true", "0.700,true"})
    void noulThreshold_isInclusiveAtPointSeven(String probability, boolean expected) {
        when(client.call(any())).thenReturn(body(probability, "0", "1", "1", "1"));

        assertThat(service("test-fake-key").assess(TICKET).needsEscalation()).isEqualTo(expected);
    }

    /** 兩個標記各自以同一門檻判定。 */
    @Test
    void noulThreshold_appliesToBothFlagsIndependently() {
        when(client.call(any())).thenReturn(body("0.7", "0.69", "1", "1", "1"));

        JevAssessment result = service("test-fake-key").assess(TICKET);

        assertThat(result.needsEscalation()).isTrue();
        assertThat(result.securityIncident()).isFalse();
    }

    /** 門檻來自設定（ai.jev.threshold），不是寫死的 0.7。 */
    @Test
    void noulThreshold_comesFromProperties() {
        when(client.call(any())).thenReturn(body("0.8", "0.85", "1", "1", "1"));
        JevAssessmentService strict = new JevAssessmentService(
                new JevProperties("test-fake-key", null, null, 0.85, null), client, converter);

        JevAssessment result = strict.assess(TICKET);

        assertThat(result.needsEscalation()).isFalse();
        assertThat(result.securityIncident()).isTrue();
    }

    @Test
    void scoreBoundaries_zeroAndFourBecomeOneAndFive() {
        when(client.call(any())).thenReturn(body("0.1", "0.1", "0", "4", "4"));

        JevAssessment result = service("test-fake-key").assess(TICKET);

        assertThat(result.difficultyScore()).isEqualByComparingTo("1.00");
        assertThat(result.urgencyScore()).isEqualByComparingTo("5.00");
        assertThat(result.impactScore()).isEqualByComparingTo("5.00");
    }

    @Test
    void notConfigured_doesNotCallJev_allNull_andLogsFiveDegradations() {
        JevAssessment result = service("").assess(TICKET);

        verify(client, never()).call(any());
        assertThat(result).isEqualTo(new JevAssessment(null, null, null, null, null));
        assertThat(degradationCount()).isEqualTo(5);
        assertThat(logs.text()).contains("NOT_CONFIGURED");
    }

    @Test
    void blankKey_isTreatedAsNotConfigured() {
        JevAssessment result = service("   ").assess(TICKET);

        verify(client, never()).call(any());
        assertThat(result.impactScore()).isNull();
    }

    @Test
    void timeout_allNull_noRetry_andLogsEachFailedQuestion() {
        when(client.call(any())).thenThrow(new JevCallException(JevFailureType.TIMEOUT));

        JevAssessment result = service("test-fake-key").assess(TICKET);

        verify(client, org.mockito.Mockito.times(1)).call(any());
        assertThat(result).isEqualTo(new JevAssessment(null, null, null, null, null));
        assertThat(degradationCount()).isEqualTo(5);
        assertThat(logs.text()).contains("TIMEOUT");
    }

    @Test
    void unexpectedException_isCallError_andDoesNotPropagate() {
        when(client.call(any())).thenThrow(new IllegalStateException("boom"));

        JevAssessment result = service("test-fake-key").assess(TICKET);

        assertThat(result.difficultyScore()).isNull();
        assertThat(logs.text()).contains("CALL_ERROR").doesNotContain("boom");
    }

    @Test
    void missingQuestion_onlyThatItemIsNull_andOneDegradation() {
        when(client.call(any())).thenReturn(("{\"answers\":{\"needs_escalation\":{\"type\":\"noul\",\"noul\":0.9},"
                + "\"security_incident\":{\"type\":\"noul\",\"noul\":0.1},"
                + "\"difficulty\":{\"type\":\"score\",\"score\":2},\"urgency\":{\"type\":\"score\",\"score\":3}}}")
                .getBytes(StandardCharsets.UTF_8));

        JevAssessment result = service("test-fake-key").assess(TICKET);

        assertThat(result.impactScore()).isNull();
        assertThat(result.needsEscalation()).isTrue();
        assertThat(result.urgencyScore()).isEqualByComparingTo("4.00");
        assertThat(degradationCount()).isEqualTo(1);
        assertThat(logs.text()).contains("題目=impact", "失敗類型=MISSING");
    }

    @Test
    void typeMismatch_andOutOfRange_areNullAndLogged() {
        when(client.call(any())).thenReturn(body("\"0.9\"", "0.2", "3", "7", "2"));

        JevAssessment result = service("test-fake-key").assess(TICKET);

        assertThat(result.needsEscalation()).isNull();
        assertThat(result.securityIncident()).isFalse();
        assertThat(result.urgencyScore()).isNull();
        assertThat(logs.text()).contains("題目=needs_escalation", "失敗類型=TYPE_MISMATCH",
                "題目=urgency", "失敗類型=OUT_OF_RANGE");
    }

    @Test
    void degradationLog_isWarnWithImportantMarker() {
        when(client.call(any())).thenThrow(new JevCallException(JevFailureType.UPSTREAM_ERROR));

        service("test-fake-key").assess(TICKET);

        List<ILoggingEvent> events = logs.events();
        assertThat(events).hasSize(5);
        assertThat(events).allSatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getMarkerList()).anyMatch(m -> m.contains(LogMarkers.IMPORTANT));
        });
    }

    /** log 只含工單 id、事件 id、題目與失敗類型；不含標題、描述或 Jev 回傳原文。 */
    @Test
    void logs_containOnlyIdsQuestionAndFailureType() {
        when(client.call(any())).thenReturn(("{\"answers\":{\"needs_escalation\":{\"type\":\"noul\",\"noul\":\""
                + RAW_MARKER + "\"}},\"debug\":\"" + RAW_MARKER + "\"}").getBytes(StandardCharsets.UTF_8));

        service("test-fake-key").assess(TICKET);

        String text = logs.text();
        assertThat(text).contains("ticketId=42", "eventId=" + EVENT_ID, "題目=needs_escalation",
                "失敗類型=TYPE_MISMATCH");
        assertThat(text).doesNotContain(SECRET_TITLE, SECRET_DESCRIPTION, RAW_MARKER, "test-fake-key");
    }

    /** 失敗時的 log 也不含金鑰（呼叫例外、未預期例外都一樣）。 */
    @Test
    void failureLogs_neverContainApiKey() {
        when(client.call(any()))
                .thenThrow(new JevCallException(JevFailureType.UPSTREAM_ERROR))
                .thenThrow(new IllegalStateException("Bearer test-fake-key"));

        service("test-fake-key").assess(TICKET);
        service("test-fake-key").assess(TICKET);

        assertThat(logs.text()).contains("UPSTREAM_ERROR", "CALL_ERROR").doesNotContain("test-fake-key");
    }
}

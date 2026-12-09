package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.messaging.PoisonMessageException;
import com.smartticket.aiassist.web.RequestIdValve;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;

/**
 * 「工單已建立」訊息的處理（architecture.md 5.2、第 7 節）：毒訊息、request id、Jev 失敗仍發布、發布失敗原樣丟出、log 內容。
 * Jev 呼叫以假物件替代；判斷邏輯使用真實的 {@link JevAssessmentService}。
 */
class TicketCreatedHandlerTest {

    private static final String EVENT_ID = "3f1c2b8e-1111-4222-8333-444455556666";
    private static final String SECRET_TITLE = "SECRET-TITLE-8801";
    private static final String SECRET_DESCRIPTION = "SECRET-DESCRIPTION-8802";
    private static final String VALID_BODY = "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":42,"
            + "\"title\":\"" + SECRET_TITLE + "\",\"description\":\"" + SECRET_DESCRIPTION + "\","
            + "\"priority\":\"P2\",\"category\":\"NETWORK\",\"requestId\":\"req-body\"}";
    private static final String JEV_OK = "{\"answers\":{"
            + "\"needs_escalation\":{\"type\":\"noul\",\"noul\":0.9},"
            + "\"security_incident\":{\"type\":\"noul\",\"noul\":0.2},"
            + "\"difficulty\":{\"type\":\"score\",\"score\":3},"
            + "\"urgency\":{\"type\":\"score\",\"score\":4},"
            + "\"impact\":{\"type\":\"score\",\"score\":2}}}";

    private final JevClient client = mock(JevClient.class);
    private final JevResultPublisher publisher = mock(JevResultPublisher.class);
    private TicketCreatedHandler handler;
    private LogCapture logs;

    @BeforeEach
    void setUp() {
        JevProperties properties = new JevProperties("test-fake-key", null, null, 0.7, null);
        JevAssessmentService assessment = new JevAssessmentService(properties, client,
                new JevConverter(new ObjectMapper()));
        handler = new TicketCreatedHandler(new ObjectMapper(), assessment, publisher);
        logs = new LogCapture();
    }

    @AfterEach
    void tearDown() {
        logs.close();
        MDC.clear();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void validEvent_publishesResultWithNewEventIdAndDecisions() {
        when(client.call(any())).thenReturn(bytes(JEV_OK));

        handler.handle(bytes(VALID_BODY), "req-header");

        ArgumentCaptor<JevResultMessage> result = ArgumentCaptor.forClass(JevResultMessage.class);
        verify(publisher).publish(result.capture(), eq("req-header"));
        JevResultMessage message = result.getValue();
        assertThat(message.eventId()).isNotEqualTo(EVENT_ID);
        assertThat(UUID.fromString(message.eventId())).isNotNull();
        assertThat(message.ticketId()).isEqualTo(42L);
        assertThat(message.needsEscalation()).isTrue();
        assertThat(message.securityIncident()).isFalse();
        assertThat(message.difficultyScore()).isEqualByComparingTo("3.00");
        assertThat(message.urgencyScore()).isEqualByComparingTo("4.00");
        assertThat(message.impactScore()).isEqualByComparingTo("2.00");
    }

    /** 事件的 title、description、priority、category 原樣放進 Jev 請求的 state。 */
    @Test
    void eventFields_areSentToJevAsState() {
        when(client.call(any())).thenReturn(bytes(JEV_OK));

        handler.handle(bytes(VALID_BODY), null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> request = ArgumentCaptor.forClass(Map.class);
        verify(client).call(request.capture());
        assertThat(request.getValue().get("state")).isEqualTo(Map.of(
                "title", SECRET_TITLE, "description", SECRET_DESCRIPTION, "priority", "P2", "category", "NETWORK"));
    }

    /** 消費端忽略未知欄位（architecture.md 9.6）：多出的欄位不影響處理，也不是毒訊息。 */
    @Test
    void unknownFields_areIgnored() {
        when(client.call(any())).thenReturn(bytes(JEV_OK));
        String withExtras = VALID_BODY.replace("}", ",\"futureField\":{\"a\":[1,2]},\"assigneeId\":7}");

        handler.handle(bytes(withExtras), "req-header");

        verify(publisher).publish(any(), eq("req-header"));
    }

    /** description、priority、category、requestId 缺漏或為 null 時照常處理（視為沒有值）。 */
    @Test
    void optionalFieldsMissingOrNull_areProcessed() {
        when(client.call(any())).thenReturn(bytes(JEV_OK));
        String minimal = "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":42,\"title\":\"x\","
                + "\"description\":null,\"priority\":null}";

        handler.handle(bytes(minimal), null);

        verify(publisher).publish(any(), eq(null));
    }

    @Test
    void nullBody_isPoison() {
        assertThatThrownBy(() -> handler.handle(null, null)).isInstanceOf(PoisonMessageException.class);

        verify(client, never()).call(any());
        verify(publisher, never()).publish(any(), any());
    }

    /** request id：header 合法就沿用；沒有就取事件內的 requestId。 */
    @Test
    void requestId_headerFirst_thenBodyFallback() {
        when(client.call(any())).thenReturn(bytes(JEV_OK));

        handler.handle(bytes(VALID_BODY), null);
        handler.handle(bytes(VALID_BODY), "bad id!");

        ArgumentCaptor<String> requestIds = ArgumentCaptor.forClass(String.class);
        verify(publisher, org.mockito.Mockito.times(2)).publish(any(), requestIds.capture());
        assertThat(requestIds.getAllValues()).containsExactly("req-body", "req-body");
    }

    /** header 與事件內的 requestId 格式都不合法：不帶 X-Request-Id（不把任意內容放進 header 與 log）。 */
    @Test
    void requestId_invalidEverywhere_isNotForwarded() {
        when(client.call(any())).thenReturn(bytes(JEV_OK));
        String invalidInBody = VALID_BODY.replace("req-body", "bad id!");

        handler.handle(bytes(invalidInBody), "bad id!");

        verify(publisher).publish(any(), eq(null));
    }

    @Test
    void requestId_missingEverywhere_isNull() {
        when(client.call(any())).thenReturn(bytes(JEV_OK));
        String withoutRequestId = VALID_BODY.replace(",\"requestId\":\"req-body\"", "");

        handler.handle(bytes(withoutRequestId), null);

        verify(publisher).publish(any(), eq(null));
    }

    /** Jev 逾時仍發布結果，各項為 null，不丟例外。 */
    @Test
    void jevTimeout_stillPublishesWithNulls() {
        when(client.call(any())).thenThrow(new JevCallException(JevFailureType.TIMEOUT));

        handler.handle(bytes(VALID_BODY), "req-header");

        ArgumentCaptor<JevResultMessage> result = ArgumentCaptor.forClass(JevResultMessage.class);
        verify(publisher).publish(result.capture(), any());
        assertThat(result.getValue().needsEscalation()).isNull();
        assertThat(result.getValue().securityIncident()).isNull();
        assertThat(result.getValue().difficultyScore()).isNull();
        assertThat(result.getValue().urgencyScore()).isNull();
        assertThat(result.getValue().impactScore()).isNull();
        assertThat(result.getValue().ticketId()).isEqualTo(42L);
    }

    @Test
    void notConfigured_stillPublishesWithNulls_withoutCallingJev() {
        JevAssessmentService unconfigured = new JevAssessmentService(
                new JevProperties("", null, null, 0.7, null), client, new JevConverter(new ObjectMapper()));
        TicketCreatedHandler unconfiguredHandler = new TicketCreatedHandler(new ObjectMapper(), unconfigured,
                publisher);

        unconfiguredHandler.handle(bytes(VALID_BODY), null);

        verify(client, never()).call(any());
        // VALID_BODY 帶有 requestId，header 缺漏時沿用事件內的值
        verify(publisher).publish(any(), eq("req-body"));
    }

    /** 毒訊息：不呼叫 Jev、不發布，直接丟出 PoisonMessageException 進死信。 */
    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "not json",
            "[]",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":42,\"title\":\"x\"} trailing",
            "{\"ticketId\":42,\"title\":\"x\"}",
            "{\"eventId\":\"not-a-uuid\",\"ticketId\":42,\"title\":\"x\"}",
            "{\"eventId\":12,\"ticketId\":42,\"title\":\"x\"}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"title\":\"x\"}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":\"42\",\"title\":\"x\"}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":1.5,\"title\":\"x\"}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":42}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":42,\"title\":7}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":42,\"title\":\"x\",\"description\":7}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":42,\"title\":\"x\",\"priority\":{}}"
    })
    void poisonMessage_isNotProcessed_andNotPublished(String body) {
        assertThatThrownBy(() -> handler.handle(bytes(body), null))
                .isInstanceOf(PoisonMessageException.class);

        verify(client, never()).call(any());
        verify(publisher, never()).publish(any(), any());
    }

    /** 發布失敗原樣丟出，交給消費端的重試策略（重試時會再呼叫一次 Jev）。 */
    @Test
    void publishFailure_isRethrown_andLoggedWithoutContent() {
        when(client.call(any())).thenReturn(bytes(JEV_OK));
        doThrow(new IllegalStateException("broker secret-host.internal")).when(publisher)
                .publish(any(), anyString());

        assertThatThrownBy(() -> handler.handle(bytes(VALID_BODY), "req-header"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(logs.text()).contains("ticketId=42", "eventId=" + EVENT_ID, "IllegalStateException")
                .doesNotContain(SECRET_TITLE, SECRET_DESCRIPTION, "secret-host");
    }

    /** log 只記工單 id、事件 id、題目與失敗類型，不記 title、description 與 Jev 回傳原文。 */
    @Test
    void logs_neverContainTitleDescriptionOrRawJevOutput() {
        when(client.call(any())).thenReturn(bytes("{\"answers\":{\"impact\":{\"type\":\"score\",\"score\":\"x\"}},"
                + "\"raw\":\"" + SECRET_TITLE + "\"}"));

        handler.handle(bytes(VALID_BODY), "req-header");

        assertThat(logs.text()).contains("ticketId=42", "題目=impact").doesNotContain(SECRET_TITLE,
                SECRET_DESCRIPTION);
    }

    @Test
    void poisonLog_neverContainsBodyContent() {
        String body = "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":\"" + SECRET_TITLE + "\",\"title\":\"x\"}";

        assertThatThrownBy(() -> handler.handle(bytes(body), null)).isInstanceOf(PoisonMessageException.class);

        assertThat(logs.text()).contains("ticketId").doesNotContain(SECRET_TITLE);
    }

    @Test
    void mdc_isClearedAfterHandling_evenOnFailure() {
        when(client.call(any())).thenReturn(bytes(JEV_OK));
        doThrow(new IllegalStateException("x")).when(publisher).publish(any(), any());

        assertThatThrownBy(() -> handler.handle(bytes(VALID_BODY), "req-header"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(MDC.get(RequestIdValve.MDC_KEY)).isNull();
    }
}

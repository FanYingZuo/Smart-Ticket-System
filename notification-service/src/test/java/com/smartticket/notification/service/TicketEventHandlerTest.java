package com.smartticket.notification.service;

import com.smartticket.notification.TestEvents;
import com.smartticket.notification.event.TicketStatusChangedEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class TicketEventHandlerTest {

    private final NotificationService notificationService = mock(NotificationService.class);
    private final TicketEventHandler handler = new TicketEventHandler(TestEvents.objectMapper(), notificationService);

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void validEvent_isPassedToService() {
        handler.handle(TestEvents.json("req-1"), null);

        ArgumentCaptor<TicketStatusChangedEvent> captor = ArgumentCaptor.forClass(TicketStatusChangedEvent.class);
        verify(notificationService).record(captor.capture());
        TicketStatusChangedEvent event = captor.getValue();
        assertThat(event.eventId()).isEqualTo(TestEvents.EVENT_ID);
        assertThat(event.ticketId()).isEqualTo(7L);
        assertThat(event.fromStatus()).isEqualTo("ASSIGNED");
        assertThat(event.toStatus()).isEqualTo("PENDING");
        assertThat(event.changedBy()).isEqualTo("engineer_a");
        assertThat(event.changedAt()).hasToString("2026-11-20T17:30:15.123456");
        assertThat(event.requestId()).isEqualTo("req-1");
    }

    @Test
    void unknownFields_areIgnored() {
        String json = new String(TestEvents.json("req-1"), StandardCharsets.UTF_8)
                .replace("}", ",\"futureField\":\"x\"}");

        handler.handle(json.getBytes(StandardCharsets.UTF_8), null);

        verify(notificationService).record(any());
    }

    // ---- request id ----

    @Test
    void requestIdFromEvent_isInMdcWhileProcessing_andCleared() {
        List<String> seen = captureMdcDuringProcessing();

        handler.handle(TestEvents.json("req-from-event"), "req-from-header");

        assertThat(seen).containsExactly("req-from-event");
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void requestIdFromHeader_isUsed_whenEventHasNone() {
        List<String> seen = captureMdcDuringProcessing();

        handler.handle(TestEvents.json(null), "req-from-header");

        assertThat(seen).containsExactly("req-from-header");
    }

    @Test
    void invalidHeaderRequestId_isDiscarded_andNewIdIsGenerated() {
        List<String> seen = captureMdcDuringProcessing();

        handler.handle(TestEvents.json(null), "also bad!");

        assertThat(seen).singleElement().satisfies(id -> {
            assertThat(id).matches("[A-Za-z0-9_-]{1,64}");
            assertThat(id).doesNotContain("bad");
        });
    }

    /** 事件內的 requestId 格式不合法：毒訊息，不處理、不寫入資料。 */
    @ParameterizedTest
    @ValueSource(strings = {"bad id\\nforged", "has space", "semi;colon", "", "中文"})
    void invalidEventRequestId_isPoison_andNotProcessed(String requestId) {
        assertThatThrownBy(() -> handler.handle(TestEvents.json(requestId), "req-ok"))
                .isInstanceOf(PoisonMessageException.class);

        verify(notificationService, never()).record(any());
    }

    @Test
    void tooLongEventRequestId_isPoison() {
        assertThatThrownBy(() -> handler.handle(TestEvents.json("a".repeat(65)), null))
                .isInstanceOf(PoisonMessageException.class);
        verify(notificationService, never()).record(any());
    }

    @Test
    void maxLengthEventRequestId_isAccepted() {
        handler.handle(TestEvents.json("a".repeat(64)), null);

        verify(notificationService).record(any());
    }

    @Test
    void mdcIsClearedAfterFailure() {
        doThrow(new IllegalStateException("db down")).when(notificationService).record(any());

        assertThatThrownBy(() -> handler.handle(TestEvents.json("req-1"), null))
                .isInstanceOf(IllegalStateException.class);

        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void previousMdcOfOtherMessagesDoesNotLeak() {
        handler.handle(TestEvents.json("req-a"), null);
        List<String> seen = captureMdcDuringProcessing();

        handler.handle(TestEvents.json("req-b"), null);

        assertThat(seen).containsExactly("req-b");
    }

    // ---- 毒訊息 ----

    @ParameterizedTest
    @ValueSource(strings = {
            "not json",
            "[]",
            "{}",
            "{\"eventId\":\"not-a-uuid\",\"ticketId\":7,\"fromStatus\":\"A\",\"toStatus\":\"B\","
                    + "\"changedBy\":\"x\",\"changedAt\":\"2026-11-20T17:30:15\"}",
            "{\"eventId\":\"0b0c7a3e-1111-4222-8333-444455556666\",\"fromStatus\":\"A\",\"toStatus\":\"B\","
                    + "\"changedBy\":\"x\",\"changedAt\":\"2026-11-20T17:30:15\"}",
            "{\"eventId\":\"0b0c7a3e-1111-4222-8333-444455556666\",\"ticketId\":7,\"fromStatus\":\"A\","
                    + "\"toStatus\":\"B\",\"changedBy\":\"x\",\"changedAt\":\"yesterday\"}",
            "{\"eventId\":\"0b0c7a3e-1111-4222-8333-444455556666\",\"ticketId\":\"abc\",\"fromStatus\":\"A\","
                    + "\"toStatus\":\"B\",\"changedBy\":\"x\",\"changedAt\":\"2026-11-20T17:30:15\"}",
            "{\"eventId\":\"0b0c7a3e-1111-4222-8333-444455556666\",\"ticketId\":7,\"fromStatus\":\"A\","
                    + "\"toStatus\":\"\",\"changedBy\":\"x\",\"changedAt\":\"2026-11-20T17:30:15\"}"
    })
    void unparseableOrIncompleteMessage_isPoison_andNotProcessed(String body) {
        assertThatThrownBy(() -> handler.handle(body.getBytes(StandardCharsets.UTF_8), null))
                .isInstanceOf(PoisonMessageException.class);

        verify(notificationService, never()).record(any());
    }

    @Test
    void emptyBody_isPoison() {
        assertThatThrownBy(() -> handler.handle(new byte[0], null)).isInstanceOf(PoisonMessageException.class);
        assertThatThrownBy(() -> handler.handle(null, null)).isInstanceOf(PoisonMessageException.class);
    }

    /** 毒訊息的例外訊息只含本系統自訂文字，不帶原始內容。 */
    @Test
    void poisonMessage_doesNotEchoTheBody() {
        assertThatThrownBy(() -> handler.handle("secret-token-abc".getBytes(StandardCharsets.UTF_8), null))
                .isInstanceOf(PoisonMessageException.class)
                .hasMessageNotContaining("secret-token-abc");
    }

    @Test
    void processingFailure_isRethrownAsIs_forRetry() {
        IllegalStateException failure = new IllegalStateException("db down");
        doThrow(failure).when(notificationService).record(any());

        assertThatThrownBy(() -> handler.handle(TestEvents.json("req-1"), null)).isSameAs(failure);
    }

    private List<String> captureMdcDuringProcessing() {
        List<String> seen = new ArrayList<>();
        doAnswer(invocation -> {
            seen.add(MDC.get("requestId"));
            return true;
        }).when(notificationService).record(any());
        return seen;
    }
}

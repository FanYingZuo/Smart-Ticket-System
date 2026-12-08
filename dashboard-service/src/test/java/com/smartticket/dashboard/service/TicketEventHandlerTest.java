package com.smartticket.dashboard.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.dashboard.event.TicketSnapshot;
import com.smartticket.dashboard.messaging.PoisonMessageException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 事件訊息的解析、驗證與路由（architecture.md 6.4、9.6）。 */
class TicketEventHandlerTest {

    private static final String STATUS_CHANGED = "ticket.status.changed";
    private static final String REASSIGNED = "ticket.reassigned";
    private static final String EVENT_ID = "3f2504e0-4f89-41d3-9a0c-0305e82c3301";

    private TicketSlaViewService viewService;
    private TicketEventHandler handler;

    @BeforeEach
    void setUp() {
        viewService = mock(TicketSlaViewService.class);
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        handler = new TicketEventHandler(objectMapper, viewService);
    }

    private static String statusChanged(String eventId, String ticketId, String version, String priority) {
        return """
                {"eventId":"%s","ticketId":%s,"fromStatus":"ASSIGNED","toStatus":"PENDING",
                 "changedBy":"eng01","changedAt":"2026-12-08T10:00:00","requestId":"req-1",
                 "ticket":{"priority":"%s","status":"PENDING","assignedTeam":"network","assigneeId":3,
                   "createdAt":"2026-12-07T09:00:00","respondedAt":"2026-12-07T09:30:00","resolvedAt":null,
                   "responseBreached":false,"resolutionBreached":null,"version":%s}}
                """.formatted(eventId, ticketId, priority, version);
    }

    private static String statusChangedValid() {
        return statusChanged(EVENT_ID, "7", "4", "P1");
    }

    private static String reassigned() {
        return """
                {"eventId":"%s","ticketId":7,"fromTeam":"general","toTeam":"network","changedBy":"admin",
                 "changedAt":"2026-12-08T10:00:00","requestId":"req-2",
                 "ticket":{"priority":"P2","status":"ASSIGNED","assignedTeam":"network","assigneeId":4,
                   "createdAt":"2026-12-07T09:00:00","respondedAt":null,"resolvedAt":null,
                   "responseBreached":null,"resolutionBreached":null,"version":6}}
                """.formatted(EVENT_ID);
    }

    private void handleStatusChanged(String json) {
        handler.handle(STATUS_CHANGED, json.getBytes(StandardCharsets.UTF_8), null);
    }

    @Test
    void statusChangedEvent_isWrittenWithItsSnapshot() {
        handleStatusChanged(statusChangedValid());

        TicketSnapshot expected = new TicketSnapshot("P1", "PENDING", "network", 3L,
                LocalDateTime.of(2026, 12, 7, 9, 0), LocalDateTime.of(2026, 12, 7, 9, 30), null,
                false, null, 4L);
        verify(viewService).apply(EVENT_ID, 7L, expected);
    }

    @Test
    void reassignedEvent_isWrittenWithItsSnapshot() {
        handler.handle(REASSIGNED, reassigned().getBytes(StandardCharsets.UTF_8), null);

        verify(viewService).apply(anyString(), anyLong(), any(TicketSnapshot.class));
        verify(viewService).apply(EVENT_ID, 7L, new TicketSnapshot("P2", "ASSIGNED", "network", 4L,
                LocalDateTime.of(2026, 12, 7, 9, 0), null, null, null, null, 6L));
    }

    @Test
    void unknownFieldsAreIgnored() {
        String withExtra = statusChangedValid()
                .replace("\"requestId\":\"req-1\"", "\"requestId\":\"req-1\",\"newField\":{\"x\":1}")
                .replace("\"version\":4", "\"version\":4,\"title\":\"不應出現的欄位\"");

        handleStatusChanged(withExtra);

        verify(viewService).apply(anyString(), anyLong(), any(TicketSnapshot.class));
    }

    @Test
    void unknownRoutingKeyIsPoison() {
        assertThatThrownBy(() -> handler.handle("ticket.created", statusChangedValid().getBytes(), null))
                .isInstanceOf(PoisonMessageException.class);
        verify(viewService, never()).apply(anyString(), anyLong(), any());
    }

    @Test
    void emptyOrNullBodyOrNullJsonIsPoison() {
        assertPoison(new byte[0]);
        assertPoison((byte[]) null);
        assertPoison("null".getBytes(StandardCharsets.UTF_8));
        assertPoison("not json".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void typeMismatchIsPoison() {
        assertPoison(statusChanged(EVENT_ID, "\"seven\"", "4", "P1").getBytes(StandardCharsets.UTF_8));
        assertPoison(statusChanged(EVENT_ID, "7", "\"four\"", "P1").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void invalidRequiredFieldsArePoison() {
        assertPoison(statusChanged("not-a-uuid", "7", "4", "P1").getBytes(StandardCharsets.UTF_8));
        assertPoison(statusChanged(EVENT_ID, "0", "4", "P1").getBytes(StandardCharsets.UTF_8));
        assertPoison(statusChanged(EVENT_ID, "7", "4", "P9").getBytes(StandardCharsets.UTF_8));
        assertPoison(statusChanged(EVENT_ID, "7", "4", "P1").replace("\"status\":\"PENDING\"", "\"status\":\"\"")
                .getBytes(StandardCharsets.UTF_8));
        assertPoison(statusChanged(EVENT_ID, "7", "4", "P1").replace("\"version\":4", "\"version\":null")
                .getBytes(StandardCharsets.UTF_8));
        assertPoison(statusChanged(EVENT_ID, "7", "4", "P1").replace("\"createdAt\":\"2026-12-07T09:00:00\"", "\"createdAt\":null")
                .getBytes(StandardCharsets.UTF_8));
        assertPoison(statusChanged(EVENT_ID, "7", "4", "P1").replace("\"assignedTeam\":\"network\"",
                "\"assignedTeam\":\"" + "x".repeat(256) + "\"").getBytes(StandardCharsets.UTF_8));
        // 缺少 ticket 快照
        assertPoison("""
                {"eventId":"%s","ticketId":7,"changedAt":"2026-12-08T10:00:00"}""".formatted(EVENT_ID)
                .getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void invalidRequestIdIsReplacedNotRejected() {
        AtomicReference<String> seen = new AtomicReference<>();
        doAnswer(invocation -> {
            seen.set(MDC.get("requestId"));
            return true;
        }).when(viewService).apply(anyString(), anyLong(), any());

        handler.handle(STATUS_CHANGED, statusChanged(EVENT_ID, "7", "4", "P1")
                .replace("\"requestId\":\"req-1\"", "\"requestId\":\"bad id!\"").getBytes(StandardCharsets.UTF_8),
                "header-9");

        // 事件內的 requestId 不合法：沿用訊息 header 的 id，不採用未驗證的值
        assertThat(seen.get()).isEqualTo("header-9");
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void validEventRequestIdIsUsedForLogContext() {
        AtomicReference<String> seen = new AtomicReference<>();
        doAnswer(invocation -> {
            seen.set(MDC.get("requestId"));
            return true;
        }).when(viewService).apply(anyString(), anyLong(), any());

        handleStatusChanged(statusChangedValid());

        assertThat(seen.get()).isEqualTo("req-1");
    }

    @Test
    void databaseFailureIsRethrownNotPoison() {
        doThrow(new IllegalStateException("db down")).when(viewService).apply(anyString(), anyLong(), any());

        assertThatThrownBy(() -> handleStatusChanged(statusChangedValid()))
                .isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(PoisonMessageException.class);
        assertThat(MDC.get("requestId")).isNull();
    }

    private void assertPoison(byte[] body) {
        assertThatThrownBy(() -> handler.handle(STATUS_CHANGED, body, null))
                .isInstanceOf(PoisonMessageException.class);
    }

}

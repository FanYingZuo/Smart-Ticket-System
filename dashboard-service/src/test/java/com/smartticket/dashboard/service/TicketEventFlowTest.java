package com.smartticket.dashboard.service;

import com.smartticket.dashboard.entity.TicketSlaView;
import com.smartticket.dashboard.messaging.PoisonMessageException;
import com.smartticket.dashboard.repository.TicketSlaViewRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 事件到讀取模型的完整路徑（architecture.md 8.4、9.6），使用真實的資料表（H2）：
 * 重複事件冪等、舊版本丟棄、重開清空 resolved_at、轉派更新組別、毒訊息不寫入。
 * 不連 RabbitMQ：直接以 {@link TicketEventHandler} 處理訊息內容。
 */
@SpringBootTest
class TicketEventFlowTest {

    private static final String STATUS = "ticket.status.changed";
    private static final String REASSIGNED = "ticket.reassigned";
    private static final Long TICKET = 900L;

    @Autowired
    private TicketEventHandler handler;

    @Autowired
    private TicketSlaViewRepository repository;

    @BeforeEach
    void cleanUp() {
        repository.deleteAll();
    }

    private void handle(String routingKey, String json) {
        handler.handle(routingKey, json.getBytes(StandardCharsets.UTF_8), null);
    }

    /** 狀態變更事件：eventId 每次不同（不同事件），快照版本由參數決定。 */
    private static String statusChanged(String eventId, String status, String resolvedAt, long version) {
        return """
                {"eventId":"%s","ticketId":%d,"fromStatus":"X","toStatus":"%s","changedBy":"eng",
                 "changedAt":"2026-12-08T10:00:00","requestId":"req-%d",
                 "ticket":{"priority":"P1","status":"%s","assignedTeam":"network","assigneeId":3,
                   "createdAt":"2026-12-07T09:00:00","respondedAt":"2026-12-07T09:30:00","resolvedAt":%s,
                   "responseBreached":false,"resolutionBreached":%s,"version":%d,"title":"忽略"}}
                """.formatted(eventId, TICKET, status, version, status,
                resolvedAt == null ? "null" : "\"" + resolvedAt + "\"",
                resolvedAt == null ? "null" : "false", version);
    }

    private static String eventId(int n) {
        return String.format("00000000-0000-4000-8000-%012d", n);
    }

    private TicketSlaView stored() {
        return repository.findById(TICKET).orElseThrow();
    }

    @Test
    void newerSnapshotIsWritten_andRedeliveryIsIdempotent() {
        String event = statusChanged(eventId(1), "CLOSED", "2026-12-08T08:00:00", 2L);

        handle(STATUS, event);
        handle(STATUS, event);

        assertThat(repository.count()).isEqualTo(1);
        TicketSlaView view = stored();
        assertThat(view.getStatus()).isEqualTo("CLOSED");
        assertThat(view.getTicketVersion()).isEqualTo(2L);
        assertThat(view.getResolvedAt()).isEqualTo(LocalDateTime.of(2026, 12, 8, 8, 0));
    }

    @Test
    void olderSnapshotArrivingLateIsDiscarded() {
        handle(STATUS, statusChanged(eventId(2), "PENDING", null, 5L));

        handle(STATUS, statusChanged(eventId(3), "ASSIGNED", null, 4L));

        TicketSlaView view = stored();
        assertThat(view.getTicketVersion()).isEqualTo(5L);
        assertThat(view.getStatus()).isEqualTo("PENDING");
    }

    @Test
    void reopenClearsResolvedAt() {
        handle(STATUS, statusChanged(eventId(4), "CLOSED", "2026-12-08T08:00:00", 3L));
        assertThat(stored().getResolvedAt()).isNotNull();

        handle(STATUS, statusChanged(eventId(5), "ASSIGNED", null, 4L));

        TicketSlaView view = stored();
        assertThat(view.getResolvedAt()).isNull();
        assertThat(view.getResolutionBreached()).isNull();
        assertThat(view.getStatus()).isEqualTo("ASSIGNED");
    }

    @Test
    void reassignmentUpdatesTeamFromSnapshot() {
        handle(STATUS, statusChanged(eventId(6), "ASSIGNED", null, 1L));

        handle(REASSIGNED, """
                {"eventId":"%s","ticketId":%d,"fromTeam":"network","toTeam":"software","changedBy":"admin",
                 "changedAt":"2026-12-08T10:00:00","requestId":"req-r",
                 "ticket":{"priority":"P1","status":"ASSIGNED","assignedTeam":"software","assigneeId":5,
                   "createdAt":"2026-12-07T09:00:00","respondedAt":null,"resolvedAt":null,
                   "responseBreached":null,"resolutionBreached":null,"version":2}}
                """.formatted(eventId(7), TICKET));

        TicketSlaView view = stored();
        assertThat(view.getAssignedTeam()).isEqualTo("software");
        assertThat(view.getAssigneeId()).isEqualTo(5L);
        assertThat(view.getTicketVersion()).isEqualTo(2L);
    }

    @Test
    void poisonMessageWritesNothing() {
        String missingSnapshot = """
                {"eventId":"%s","ticketId":%d,"toStatus":"CLOSED"}
                """.formatted(eventId(8), TICKET);

        assertThatThrownBy(() -> handle(STATUS, missingSnapshot))
                .isInstanceOf(PoisonMessageException.class);
        assertThat(repository.count()).isZero();
    }
}

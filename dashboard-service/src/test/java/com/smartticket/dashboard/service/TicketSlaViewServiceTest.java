package com.smartticket.dashboard.service;

import com.smartticket.dashboard.entity.TicketSlaView;
import com.smartticket.dashboard.event.TicketSnapshot;
import com.smartticket.dashboard.repository.TicketSlaViewRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 讀取模型的寫入規則（architecture.md 8.4）：版本比較、覆寫整筆、重開清空、冪等。 */
class TicketSlaViewServiceTest {

    private static final String EVENT_ID = "3f2504e0-4f89-41d3-9a0c-0305e82c3301";
    private static final Long TICKET_ID = 7L;
    /** UTC 04:00 即 Asia/Taipei 12:00；synced_at 必須是 Asia/Taipei 時間，與 JVM 預設時區無關。 */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T04:00:00Z"), ZoneOffset.UTC);

    private TicketSlaViewRepository repository;
    private TicketSlaViewService service;

    @BeforeEach
    void setUp() {
        repository = mock(TicketSlaViewRepository.class);
        service = new TicketSlaViewService(repository, CLOCK);
    }

    private static TicketSnapshot snapshot(long version, String status, LocalDateTime resolvedAt) {
        return new TicketSnapshot("P1", status, "network", 3L, LocalDateTime.of(2026, 12, 7, 9, 0),
                LocalDateTime.of(2026, 12, 7, 9, 30), resolvedAt, false, resolvedAt == null ? null : false,
                version);
    }

    private static TicketSlaView storedView(long version, LocalDateTime resolvedAt) {
        return new TicketSlaView(TICKET_ID, "P1", "CLOSED", "network", 3L, LocalDateTime.of(2026, 12, 7, 9, 0),
                LocalDateTime.of(2026, 12, 7, 9, 30), resolvedAt, false, false, version,
                LocalDateTime.of(2026, 12, 7, 10, 0));
    }

    @Test
    void newTicket_createsRowWithSnapshotValuesAndTaipeiSyncedAt() {
        when(repository.findById(TICKET_ID)).thenReturn(Optional.empty());

        boolean written = service.apply(EVENT_ID, TICKET_ID, snapshot(1L, "OPEN", null));

        assertThat(written).isTrue();
        TicketSlaView saved = captureSaved();
        assertThat(saved.getTicketId()).isEqualTo(TICKET_ID);
        assertThat(saved.getPriority()).isEqualTo("P1");
        assertThat(saved.getStatus()).isEqualTo("OPEN");
        assertThat(saved.getAssignedTeam()).isEqualTo("network");
        assertThat(saved.getAssigneeId()).isEqualTo(3L);
        assertThat(saved.getCreatedAt()).isEqualTo(LocalDateTime.of(2026, 12, 7, 9, 0));
        assertThat(saved.getTicketVersion()).isEqualTo(1L);
        assertThat(saved.getSyncedAt()).isEqualTo(LocalDateTime.of(2026, 12, 8, 12, 0));
    }

    @Test
    void newerVersion_overwritesWholeRow() {
        when(repository.findById(TICKET_ID)).thenReturn(Optional.of(storedView(2L, LocalDateTime.of(2026, 12, 7, 11, 0))));

        boolean written = service.apply(EVENT_ID, TICKET_ID, snapshot(3L, "CLOSED", LocalDateTime.of(2026, 12, 8, 8, 0)));

        assertThat(written).isTrue();
        TicketSlaView saved = captureSaved();
        assertThat(saved.getTicketVersion()).isEqualTo(3L);
        assertThat(saved.getResolvedAt()).isEqualTo(LocalDateTime.of(2026, 12, 8, 8, 0));
        assertThat(saved.getResolutionBreached()).isFalse();
    }

    @Test
    void reopenedTicket_clearsResolvedAtFromSnapshot() {
        when(repository.findById(TICKET_ID)).thenReturn(Optional.of(storedView(4L, LocalDateTime.of(2026, 12, 7, 11, 0))));

        // 重開：快照的 resolved_at 為 null，覆寫後必須清空，且 resolution_breached 也一併清為 null
        boolean written = service.apply(EVENT_ID, TICKET_ID, snapshot(5L, "ASSIGNED", null));

        assertThat(written).isTrue();
        TicketSlaView saved = captureSaved();
        assertThat(saved.getResolvedAt()).isNull();
        assertThat(saved.getResolutionBreached()).isNull();
        assertThat(saved.getStatus()).isEqualTo("ASSIGNED");
    }

    @Test
    void sameVersion_isDiscardedWithoutWriting() {
        when(repository.findById(TICKET_ID)).thenReturn(Optional.of(storedView(3L, null)));

        boolean written = service.apply(EVENT_ID, TICKET_ID, snapshot(3L, "CLOSED", LocalDateTime.of(2026, 12, 8, 8, 0)));

        assertThat(written).isFalse();
        verify(repository, never()).save(any());
    }

    @Test
    void olderVersion_isDiscardedWithoutWriting() {
        when(repository.findById(TICKET_ID)).thenReturn(Optional.of(storedView(5L, null)));

        boolean written = service.apply(EVENT_ID, TICKET_ID, snapshot(4L, "PENDING", null));

        assertThat(written).isFalse();
        verify(repository, never()).save(any());
    }

    /** 重複到達的同一則事件：第一次寫入後，第二次因版本相同而被丟棄（冪等）。 */
    @Test
    void duplicateEvent_isIdempotent() {
        when(repository.findById(TICKET_ID)).thenReturn(Optional.empty());
        TicketSnapshot snapshot = snapshot(2L, "ASSIGNED", null);
        assertThat(service.apply(EVENT_ID, TICKET_ID, snapshot)).isTrue();
        TicketSlaView firstWrite = captureSaved();

        when(repository.findById(TICKET_ID)).thenReturn(Optional.of(firstWrite));
        assertThat(service.apply(EVENT_ID, TICKET_ID, snapshot)).isFalse();

        verify(repository, org.mockito.Mockito.times(1)).save(any());
    }

    private TicketSlaView captureSaved() {
        ArgumentCaptor<TicketSlaView> captor = ArgumentCaptor.forClass(TicketSlaView.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }
}

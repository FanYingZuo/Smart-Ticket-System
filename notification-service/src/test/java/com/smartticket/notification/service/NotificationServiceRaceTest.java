package com.smartticket.notification.service;

import com.smartticket.notification.TestEvents;
import com.smartticket.notification.entity.NotificationHistory;
import com.smartticket.notification.event.TicketStatusChangedEvent;
import com.smartticket.notification.repository.NotificationHistoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 並行寫入同一個事件（唯一鍵衝突）時的處理。 */
class NotificationServiceRaceTest {

    private final NotificationHistoryRepository repository = mock(NotificationHistoryRepository.class);
    private final NotificationService service = new NotificationService(repository,
            Clock.system(ZoneId.of("Asia/Taipei")));
    private final TicketStatusChangedEvent event = new TicketStatusChangedEvent(TestEvents.EVENT_ID, 7L,
            "ASSIGNED", "PENDING", "engineer_a", LocalDateTime.of(2026, 11, 20, 17, 30, 15), null);

    @Test
    void alreadyProcessed_isNotWrittenAgain() {
        when(repository.existsByEventId(TestEvents.EVENT_ID)).thenReturn(true);

        assertThat(service.record(event)).isFalse();

        verify(repository, never()).save(any());
    }

    @Test
    void uniqueViolationFromConcurrentConsumer_isTreatedAsDuplicate() {
        // 檢查時尚未存在，寫入時對方剛好先寫入
        when(repository.existsByEventId(TestEvents.EVENT_ID)).thenReturn(false, true);
        when(repository.save(any(NotificationHistory.class))).thenThrow(new DataIntegrityViolationException("dup"));

        assertThat(service.record(event)).isFalse();
    }

    @Test
    void otherIntegrityViolation_isRethrownForRetry() {
        when(repository.existsByEventId(TestEvents.EVENT_ID)).thenReturn(false, false);
        when(repository.save(any(NotificationHistory.class))).thenThrow(new DataIntegrityViolationException("too long"));

        assertThatThrownBy(() -> service.record(event)).isInstanceOf(DataIntegrityViolationException.class);
    }
}

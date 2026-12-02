package com.smartticket.notification.service;

import com.smartticket.notification.TestEvents;
import com.smartticket.notification.entity.NotificationHistory;
import com.smartticket.notification.event.TicketStatusChangedEvent;
import com.smartticket.notification.repository.NotificationHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 以 H2 驗證寫入與冪等（資料實際 commit 後讀回）。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NotificationServiceTest {

    @Autowired
    private NotificationService service;

    @Autowired
    private TicketEventHandler handler;

    @Autowired
    private NotificationHistoryRepository repository;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
    }

    private static TicketStatusChangedEvent event(String eventId) {
        return new TicketStatusChangedEvent(eventId, 7L, "ASSIGNED", "PENDING", "engineer_a",
                LocalDateTime.of(2026, 11, 20, 17, 30, 15), "req-1");
    }

    @Test
    void record_writesOneHistoryWithEventDetails() {
        boolean written = service.record(event(TestEvents.EVENT_ID));

        assertThat(written).isTrue();
        List<NotificationHistory> all = repository.findAll();
        assertThat(all).singleElement().satisfies(history -> {
            assertThat(history.getEventId()).isEqualTo(TestEvents.EVENT_ID);
            assertThat(history.getTicketId()).isEqualTo(7L);
            assertThat(history.getFromStatus()).isEqualTo("ASSIGNED");
            assertThat(history.getToStatus()).isEqualTo("PENDING");
            assertThat(history.getChangedBy()).isEqualTo("engineer_a");
            assertThat(history.getChangedAt()).isEqualTo(LocalDateTime.of(2026, 11, 20, 17, 30, 15));
            assertThat(history.getRequestId()).isEqualTo("req-1");
            assertThat(history.getContent()).isEqualTo("工單 #7 狀態由 ASSIGNED 變更為 PENDING（操作者：engineer_a）");
            assertThat(history.getCreatedAt()).isNotNull();
        });
    }

    @Test
    void record_sameEventTwice_writesOnlyOnce() {
        assertThat(service.record(event(TestEvents.EVENT_ID))).isTrue();
        assertThat(service.record(event(TestEvents.EVENT_ID))).isFalse();

        assertThat(repository.count()).isEqualTo(1);
    }

    @Test
    void record_differentEvents_writeSeparately() {
        service.record(event(TestEvents.EVENT_ID));
        service.record(event("1b0c7a3e-1111-4222-8333-444455556666"));

        assertThat(repository.count()).isEqualTo(2);
    }

    /** 從 JSON 訊息到資料庫的完整處理：重複投遞只寫一筆。 */
    @Test
    void handler_redeliveredMessage_isIdempotent() {
        handler.handle(TestEvents.json("req-9"), null);
        handler.handle(TestEvents.json("req-9"), null);

        assertThat(repository.findAll()).singleElement()
                .satisfies(history -> assertThat(history.getRequestId()).isEqualTo("req-9"));
    }

    @Test
    void handler_poisonMessage_writesNothing() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> handler.handle("not json".getBytes(), null))
                .isInstanceOf(PoisonMessageException.class);

        assertThat(repository.count()).isZero();
    }
}

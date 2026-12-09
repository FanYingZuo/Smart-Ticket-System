package com.smartticket.ticket.autoclose;

import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.event.TicketClosedEvent;
import com.smartticket.ticket.event.TicketCreatedEvent;
import com.smartticket.ticket.event.TicketEventPublisher;
import com.smartticket.ticket.event.TicketReassignedEvent;
import com.smartticket.ticket.event.TicketStatusChangedEvent;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 端到端：完整應用程式、真實排程（間隔縮到 50 毫秒）、真實交易與資料庫，沒有任何 HTTP 請求。
 * 證明排程自己會觸發並把 Resolved 超過 168 小時的工單結案，事件在排程執行緒上發布且沒有 request id。
 * <p>
 * 為避免這個高頻排程影響其他測試：使用專屬的記憶體資料庫（不與其他測試共用資料），
 * 並以 {@code @DirtiesContext} 在本類別結束後關閉 context、停止排程。
 * 等待只用「條件成立就結束、有上限」的輪詢，不以固定 sleep 決定成敗。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.datasource.url=jdbc:h2:mem:auto-close-scheduled-run-test",
        "ticket.auto-close.interval=PT0.05S"})
@Import(AutoCloseScheduledRunTest.ScheduledRunConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AutoCloseScheduledRunTest {

    private static final LocalDateTime RESOLVED_AT = LocalDateTime.of(2026, 12, 1, 10, 0, 0, 123_456_000);

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private TestClock clock;

    @Autowired
    private CapturingPublisher publisher;

    @Test
    void scheduler_closesExpiredResolvedTickets_onItsOwn_andPublishesWithoutRequestId() throws InterruptedException {
        // 時間已到 Resolved 後 168 小時又 1 小時；之後新增的第二張也一樣到期
        clock.set(RESOLVED_AT.plusHours(169));
        Long first = resolvedTicket(RESOLVED_AT);

        waitUntil("第一張被排程結案", () -> publisher.closed.size() >= 1 && publisher.statusChanged.size() >= 1);
        Long second = resolvedTicket(RESOLVED_AT.plusMinutes(5));
        waitUntil("第二張被排程結案", () -> publisher.closed.size() >= 2 && publisher.statusChanged.size() >= 2);

        assertThat(ticketRepository.findById(first).orElseThrow().getStatus()).isEqualTo(TicketStatus.CLOSED);
        assertThat(ticketRepository.findById(second).orElseThrow().getStatus()).isEqualTo(TicketStatus.CLOSED);
        List<StatusTransition> history = statusTransitionRepository.findByTicketIdOrderByChangedAtAscIdAsc(first);
        assertThat(history).hasSize(2);
        assertThat(history.get(1).getToStatus()).isEqualTo(TicketStatus.CLOSED);
        assertThat(history.get(1).getChangedBy()).isEqualTo("SYSTEM");
        assertThat(history.get(1).getReason()).isEqualTo("Resolved 超過 7 天自動結案");

        // 排程掃描很多輪，每張只結案一次：每種事件剛好各一則、不重複
        assertThat(publisher.closed).extracting(TicketClosedEvent::ticketId).containsExactly(first, second);
        assertThat(publisher.statusChanged).extracting(TicketStatusChangedEvent::ticketId)
                .containsExactly(first, second);
        assertThat(publisher.statusChanged).allSatisfy(event -> {
            assertThat(event.fromStatus()).isEqualTo(TicketStatus.RESOLVED);
            assertThat(event.toStatus()).isEqualTo(TicketStatus.CLOSED);
            assertThat(event.changedBy()).isEqualTo("SYSTEM");
            assertThat(event.requestId()).isNull();
        });
        assertThat(publisher.closed).allSatisfy(event -> assertThat(event.requestId()).isNull());

        // 事件由排程執行緒發布（不是測試執行緒），執行緒上沒有 request id 也沒有任何 MDC
        assertThat(publisher.threadNames).isNotEmpty()
                .allSatisfy(name -> assertThat(name).startsWith("scheduling-"));
        assertThat(publisher.mdcSeen).isNotEmpty().allSatisfy(mdc -> assertThat(mdc).isNullOrEmpty());
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    private Long resolvedTicket(LocalDateTime resolvedAt) {
        Ticket ticket = new Ticket();
        ticket.setTitle("排程結案測試");
        ticket.setPriority(Priority.P3);
        ticket.setRequesterId("requester-under-test");
        ticket.setStatus(TicketStatus.RESOLVED);
        ticket.setCreatedAt(resolvedAt.minusHours(2));
        // 工單與 Resolved 歷程在同一次儲存寫入：排程不會看到只有一半的資料
        StatusTransition resolved = new StatusTransition();
        resolved.setTicket(ticket);
        resolved.setFromStatus(TicketStatus.ASSIGNED);
        resolved.setToStatus(TicketStatus.RESOLVED);
        resolved.setChangedBy("engineer_a");
        resolved.setChangedAt(resolvedAt);
        resolved.setReason("已修復");
        ticket.getStatusTransitions().add(resolved);
        return ticketRepository.save(ticket).getId();
    }

    private static void waitUntil(String description, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("等待逾時：" + description).isLessThan(deadline);
            Thread.sleep(10);
        }
    }

    /** 可由測試設定時間的時鐘；排程執行緒與測試執行緒共用，欄位為 volatile。 */
    static final class TestClock extends Clock {

        private volatile Instant instant = Instant.EPOCH;

        void set(LocalDateTime time) {
            instant = time.atZone(BusinessTimeZone.ZONE).toInstant();
        }

        @Override
        public ZoneId getZone() {
            return BusinessTimeZone.ZONE;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    /** 記錄事件與發布當下的執行緒；不連 RabbitMQ。 */
    static final class CapturingPublisher implements TicketEventPublisher {

        final List<TicketStatusChangedEvent> statusChanged = new CopyOnWriteArrayList<>();
        final List<TicketClosedEvent> closed = new CopyOnWriteArrayList<>();
        final List<String> threadNames = new CopyOnWriteArrayList<>();
        final List<Map<String, String>> mdcSeen = new CopyOnWriteArrayList<>();

        @Override
        public void publish(TicketStatusChangedEvent event) {
            threadNames.add(Thread.currentThread().getName());
            // MDC 沒有內容時 getCopyOfContextMap 為 null，改記空 Map 以便 CopyOnWriteArrayList 保存
            Map<String, String> mdc = MDC.getCopyOfContextMap();
            mdcSeen.add(mdc == null ? Map.of() : mdc);
            statusChanged.add(event);
        }

        @Override
        public void publish(TicketClosedEvent event) {
            closed.add(event);
        }

        @Override
        public void publish(TicketCreatedEvent event) {
        }

        @Override
        public void publish(TicketReassignedEvent event) {
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ScheduledRunConfig {

        @Bean
        @Primary
        TestClock scheduledRunTestClock() {
            return new TestClock();
        }

        @Bean
        @Primary
        CapturingPublisher scheduledRunPublisher() {
            return new CapturingPublisher();
        }
    }
}

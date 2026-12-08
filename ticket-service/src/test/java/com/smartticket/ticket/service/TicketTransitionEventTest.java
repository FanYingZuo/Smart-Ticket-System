package com.smartticket.ticket.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.event.TicketClosedEvent;
import com.smartticket.ticket.event.TicketCreatedEvent;
import com.smartticket.ticket.event.TicketEventDispatcher;
import com.smartticket.ticket.event.TicketEventPublisher;
import com.smartticket.ticket.event.TicketReassignedEvent;
import com.smartticket.ticket.event.TicketSnapshot;
import com.smartticket.ticket.event.TicketStatusChangedEvent;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 狀態轉移事件的發布時機與失敗隔離（architecture.md 4、6.4）。
 * 刻意不加 @Transactional：讓 Service 的交易實際 commit / rollback。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import({TicketTransitionServiceTest.ClockTestConfig.class, TicketTransitionEventTest.RecordingConfig.class})
class TicketTransitionEventTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 20, 17, 30, 15, 123_456_000);

    @Autowired
    private TicketTransitionService service;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TicketTransitionServiceTest.MutableClock clock;

    @Autowired
    private RecordingPublisher publisher;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private ListAppender<ILoggingEvent> logAppender;
    private Logger dispatcherLogger;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
        clock.set(NOW);
        publisher.reset();
        dispatcherLogger = (Logger) LoggerFactory.getLogger(TicketEventDispatcher.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        dispatcherLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        dispatcherLogger.detachAppender(logAppender);
        MDC.clear();
    }

    @Test
    void publishesOneEventWithTransitionDetails_afterCommit() {
        Long id = ticketIn(TicketStatus.OPEN);
        MDC.put("requestId", "req-123");

        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, "自動指派", "SYSTEM");

        assertThat(publisher.events).hasSize(1);
        // 狀態轉移不發布「工單已建立」事件
        assertThat(publisher.createdEvents).isEmpty();
        TicketStatusChangedEvent event = publisher.events.get(0);
        assertThat(event.ticketId()).isEqualTo(id);
        assertThat(event.fromStatus()).isEqualTo(TicketStatus.OPEN);
        assertThat(event.toStatus()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(event.changedBy()).isEqualTo("SYSTEM");
        assertThat(event.changedAt()).isEqualTo(NOW.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        assertThat(event.requestId()).isEqualTo("req-123");
        assertThat(UUID.fromString(event.eventId())).isNotNull();
    }

    /** 發布當下，另一條連線（只看得到已 commit 的資料）已經讀得到新狀態與歷程。 */
    @Test
    void publishesOnlyAfterTransactionIsCommitted() {
        Long id = ticketIn(TicketStatus.OPEN);

        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "SYSTEM");

        assertThat(publisher.statusSeenByOtherConnection).isEqualTo("ASSIGNED");
        assertThat(publisher.historyCountSeenByOtherConnection).isEqualTo(1);
    }

    @Test
    void eachTransitionGetsItsOwnEventId() {
        Long id = ticketIn(TicketStatus.OPEN);

        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "SYSTEM");
        service.transitionWithoutPermissionCheck(id, TicketStatus.PENDING, null, "engineer_a");

        assertThat(publisher.events).extracting(TicketStatusChangedEvent::eventId).doesNotHaveDuplicates()
                .hasSize(2);
    }

    @Test
    void requestIdIsNull_whenThereIsNoRequest() {
        Long id = ticketIn(TicketStatus.OPEN);

        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "SYSTEM");

        assertThat(publisher.events).singleElement()
                .satisfies(event -> assertThat(event.requestId()).isNull());
    }

    @Test
    void publishFailure_doesNotFailOrRollbackTransition_andLogsError() {
        Long id = ticketIn(TicketStatus.OPEN);
        publisher.failWith(new IllegalStateException("broker-detail-should-not-be-logged"));

        Ticket result = service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "SYSTEM");

        assertThat(result.getStatus()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(ticketRepository.findById(id).orElseThrow().getStatus()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(id)).hasSize(1);
        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.ERROR);
            assertThat(entry.getFormattedMessage())
                    .contains("ticketId=" + id)
                    .contains("IllegalStateException")
                    .doesNotContain("broker-detail-should-not-be-logged");
            assertThat(entry.getThrowableProxy()).isNull();
        });
    }

    @Test
    void rolledBackTransition_publishesNothing() {
        Long id = ticketIn(TicketStatus.OPEN);

        // changed_by 超過欄位長度，讓歷程寫入失敗
        assertThatThrownBy(() -> service.transitionWithoutPermissionCheck(
                id, TicketStatus.ASSIGNED, null, "x".repeat(256)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(publisher.events).isEmpty();
        assertThat(ticketRepository.findById(id).orElseThrow().getStatus()).isEqualTo(TicketStatus.OPEN);
    }

    @Test
    void illegalTransition_publishesNothing() {
        Long id = ticketIn(TicketStatus.CLOSED);

        assertThatThrownBy(() -> service.transitionWithoutPermissionCheck(
                id, TicketStatus.ASSIGNED, null, "engineer_a"))
                .isInstanceOf(com.smartticket.ticket.exception.BusinessException.class);

        assertThat(publisher.events).isEmpty();
    }

    /** 外層交易之後才回滾（呼叫端自己的交易）：事件不得送出。 */
    @Test
    void outerTransactionRollback_publishesNothing() {
        Long id = ticketIn(TicketStatus.OPEN);

        transactionTemplate.executeWithoutResult(status -> {
            service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "SYSTEM");
            status.setRollbackOnly();
        });

        assertThat(publisher.events).isEmpty();
        assertThat(ticketRepository.findById(id).orElseThrow().getStatus()).isEqualTo(TicketStatus.OPEN);
    }

    /** 快照欄位與提交後的資料列一致（architecture.md 9.6）。 */
    @Test
    void snapshot_matchesCommittedRow() {
        Long id = ticketIn(TicketStatus.OPEN);

        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "SYSTEM");

        TicketSnapshot snapshot = publisher.events.get(0).ticket();
        Ticket committed = ticketRepository.findById(id).orElseThrow();
        assertThat(snapshot).isEqualTo(TicketSnapshot.from(committed));
        assertThat(snapshot.status()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(snapshot.priority()).isEqualTo(Priority.P2);
        assertThat(snapshot.respondedAt()).isEqualTo(NOW.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        assertThat(snapshot.responseBreached()).isNotNull();
        assertThat(snapshot.createdAt()).isEqualTo(NOW.minusHours(2));
        assertThat(snapshot.version()).isEqualTo(committed.getVersion());
    }

    /** 快照不含 title、description（9.6）。 */
    @Test
    void snapshot_hasNoTitleOrDescription() {
        List<String> components = java.util.Arrays.stream(TicketSnapshot.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList();

        assertThat(components).doesNotContain("title", "description");
        assertThat(components).containsExactlyInAnyOrder("priority", "status", "assignedTeam", "assigneeId",
                "createdAt", "respondedAt", "resolvedAt", "responseBreached", "resolutionBreached", "version");
    }

    /**
     * 同一張工單連續轉移：每次事件的 version 嚴格遞增，最後一筆等於資料庫提交後的值（architecture.md 6.5）。
     * 若組快照前未 flush，第一筆事件的 version 會是交易前的值，與資料庫不符。
     */
    @Test
    void consecutiveTransitions_versionStrictlyIncreasesAndMatchesCommittedValue() {
        Long id = ticketIn(TicketStatus.OPEN);

        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "SYSTEM");
        service.transitionWithoutPermissionCheck(id, TicketStatus.PENDING, "等待客戶", "engineer_a");
        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "engineer_a");

        List<Long> versions = publisher.events.stream().map(e -> e.ticket().version()).toList();
        assertThat(versions).hasSize(3);
        assertThat(versions.get(0)).isLessThan(versions.get(1));
        assertThat(versions.get(1)).isLessThan(versions.get(2));
        Ticket committed = ticketRepository.findById(id).orElseThrow();
        assertThat(versions.get(2)).isEqualTo(committed.getVersion());
        assertThat(versions.get(0)).isEqualTo(committed.getVersion() - 2);
        assertThat(publisher.events.get(2).ticket().status()).isEqualTo(TicketStatus.ASSIGNED);
    }

    private Long ticketIn(TicketStatus status) {
        Ticket ticket = new Ticket();
        ticket.setTitle("測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId("requester-under-test");
        ticket.setStatus(status);
        ticket.setCreatedAt(NOW.minusHours(2));
        return ticketRepository.save(ticket).getId();
    }

    /** 記錄事件的 Publisher，並可指定發布時丟出例外。 */
    static class RecordingPublisher implements TicketEventPublisher {

        final List<TicketStatusChangedEvent> events = new CopyOnWriteArrayList<>();
        /** 本測試不經建單流程，只記錄以確認沒有多發「工單已建立」事件 */
        final List<TicketCreatedEvent> createdEvents = new CopyOnWriteArrayList<>();
        /** 轉派事件（供 TicketReassignmentEventTest 使用） */
        final List<TicketReassignedEvent> reassignedEvents = new CopyOnWriteArrayList<>();
        /** 結案事件（供 TicketClosedEventTest 使用） */
        final List<TicketClosedEvent> closedEvents = new CopyOnWriteArrayList<>();
        private volatile RuntimeException closedFailure;
        volatile String statusSeenByOtherConnection;
        volatile Integer historyCountSeenByOtherConnection;
        private volatile RuntimeException failure;
        private final JdbcTemplate jdbcTemplate;

        RecordingPublisher(JdbcTemplate jdbcTemplate) {
            this.jdbcTemplate = jdbcTemplate;
        }

        void reset() {
            events.clear();
            createdEvents.clear();
            reassignedEvents.clear();
            closedEvents.clear();
            closedFailure = null;
            failure = null;
            statusSeenByOtherConnection = null;
            historyCountSeenByOtherConnection = null;
        }

        void failWith(RuntimeException ex) {
            failure = ex;
        }

        @Override
        public void publish(TicketStatusChangedEvent event) {
            // 另一條執行緒會取得另一條連線，只讀得到已 commit 的資料
            try {
                CompletableFuture<String> status = CompletableFuture.supplyAsync(() -> jdbcTemplate.queryForObject(
                        "SELECT status FROM tickets WHERE id = ?", String.class, event.ticketId()));
                CompletableFuture<Integer> count = CompletableFuture.supplyAsync(() -> jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM status_transitions WHERE ticket_id = ?", Integer.class,
                        event.ticketId()));
                statusSeenByOtherConnection = status.get(10, TimeUnit.SECONDS);
                historyCountSeenByOtherConnection = count.get(10, TimeUnit.SECONDS);
            } catch (InterruptedException | ExecutionException | java.util.concurrent.TimeoutException ex) {
                throw new IllegalStateException(ex);
            }
            if (failure != null) {
                throw failure;
            }
            events.add(event);
        }

        @Override
        public void publish(TicketCreatedEvent event) {
            createdEvents.add(event);
        }

        @Override
        public void publish(TicketReassignedEvent event) {
            if (failure != null) {
                throw failure;
            }
            reassignedEvents.add(event);
        }

        void failClosedWith(RuntimeException ex) {
            closedFailure = ex;
        }

        @Override
        public void publish(TicketClosedEvent event) {
            if (closedFailure != null) {
                throw closedFailure;
            }
            closedEvents.add(event);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class RecordingConfig {

        @Bean
        @Primary
        RecordingPublisher recordingPublisher(JdbcTemplate jdbcTemplate) {
            return new RecordingPublisher(jdbcTemplate);
        }
    }
}

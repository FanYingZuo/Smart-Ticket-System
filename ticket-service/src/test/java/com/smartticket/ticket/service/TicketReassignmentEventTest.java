package com.smartticket.ticket.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.event.TicketEventDispatcher;
import com.smartticket.ticket.event.TicketSnapshot;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 轉派事件的發布時機與失敗隔離（architecture.md 9.6、6.5、4）。
 * 刻意不加 @Transactional：讓 Service 的交易實際 commit / rollback。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "ticket.assignment.teams.general=1,2",
        "ticket.assignment.teams.network=3,4"
})
@Import({TicketTransitionServiceTest.ClockTestConfig.class, TicketTransitionEventTest.RecordingConfig.class})
class TicketReassignmentEventTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 8, 9, 15, 0, 654_321_000);
    private static final TicketCaller ADMIN = new TicketCaller("sub-admin", "admin_a", Set.of("ADMIN"), null);

    @Autowired
    private TicketReassignmentService service;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private TicketTransitionServiceTest.MutableClock clock;

    @Autowired
    private TicketTransitionEventTest.RecordingPublisher publisher;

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
    void reassign_publishesTicketReassigned_withTeamsSnapshotAndCaller() {
        Long id = ticketIn(TicketStatus.ASSIGNED, "general", 1L);
        MDC.put("requestId", "req-77");

        service.reassign(id, "network", "換組", ADMIN);

        // 轉派不改變狀態，不發布狀態轉移事件
        assertThat(publisher.events).isEmpty();
        assertThat(publisher.reassignedEvents).singleElement().satisfies(event -> {
            assertThat(UUID.fromString(event.eventId())).isNotNull();
            assertThat(event.ticketId()).isEqualTo(id);
            assertThat(event.fromTeam()).isEqualTo("general");
            assertThat(event.toTeam()).isEqualTo("network");
            assertThat(event.changedBy()).isEqualTo("admin_a");
            assertThat(event.changedAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
            assertThat(event.requestId()).isEqualTo("req-77");

            Ticket committed = ticketRepository.findById(id).orElseThrow();
            assertThat(committed.getAssignedTeam()).isEqualTo("network");
            assertThat(committed.getAssigneeId()).isEqualTo(3L);
            assertThat(event.ticket()).isEqualTo(TicketSnapshot.from(committed));
            assertThat(event.ticket().status()).isEqualTo(TicketStatus.ASSIGNED);
            assertThat(event.ticket().assignedTeam()).isEqualTo("network");
            assertThat(event.ticket().assigneeId()).isEqualTo(3L);
        });
    }

    /** 轉派使 version 遞增，事件的 version 必須是提交後的值（architecture.md 6.5）。 */
    @Test
    void reassign_snapshotVersionIsCommittedValue() {
        Long id = ticketIn(TicketStatus.ASSIGNED, "general", 1L);
        long before = ticketRepository.findById(id).orElseThrow().getVersion();

        service.reassign(id, "network", null, ADMIN);

        long committed = ticketRepository.findById(id).orElseThrow().getVersion();
        assertThat(committed).isEqualTo(before + 1);
        assertThat(publisher.reassignedEvents).singleElement()
                .satisfies(event -> assertThat(event.ticket().version()).isEqualTo(committed));
    }

    @Test
    void reassign_fromNoTeam_hasNullFromTeam() {
        Long id = ticketIn(TicketStatus.PENDING, null, null);

        service.reassign(id, "general", null, ADMIN);

        assertThat(publisher.reassignedEvents).singleElement().satisfies(event -> {
            assertThat(event.fromTeam()).isNull();
            assertThat(event.toTeam()).isEqualTo("general");
        });
    }

    /** 外層交易回滾：轉派不得發布事件。 */
    @Test
    void outerTransactionRollback_publishesNothing() {
        Long id = ticketIn(TicketStatus.ASSIGNED, "general", 1L);

        transactionTemplate.executeWithoutResult(status -> {
            service.reassign(id, "network", null, ADMIN);
            status.setRollbackOnly();
        });

        assertThat(publisher.reassignedEvents).isEmpty();
        Ticket committed = ticketRepository.findById(id).orElseThrow();
        assertThat(committed.getAssignedTeam()).isEqualTo("general");
    }

    /** 發布失敗只記 ERROR，轉派已提交且不回滾；log 不含例外原文。 */
    @Test
    void publishFailure_doesNotRollbackReassignment_andLogsError() {
        Long id = ticketIn(TicketStatus.ASSIGNED, "general", 1L);
        publisher.failWith(new IllegalStateException("broker-detail-should-not-be-logged"));

        service.reassign(id, "network", null, ADMIN);

        Ticket committed = ticketRepository.findById(id).orElseThrow();
        assertThat(committed.getAssignedTeam()).isEqualTo("network");
        assertThat(committed.getAssigneeId()).isEqualTo(3L);
        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.ERROR);
            assertThat(entry.getFormattedMessage())
                    .contains("ticketId=" + id)
                    .contains("IllegalStateException")
                    .doesNotContain("broker-detail-should-not-be-logged");
            assertThat(entry.getThrowableProxy()).isNull();
        });
    }

    private Long ticketIn(TicketStatus status, String team, Long assigneeId) {
        Ticket ticket = new Ticket();
        ticket.setTitle("測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId("requester-under-test");
        ticket.setStatus(status);
        ticket.setAssignedTeam(team);
        ticket.setAssigneeId(assigneeId);
        ticket.setCreatedAt(NOW.minusHours(2));
        return ticketRepository.save(ticket).getId();
    }
}

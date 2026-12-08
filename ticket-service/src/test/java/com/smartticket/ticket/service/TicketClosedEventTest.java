package com.smartticket.ticket.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.event.TicketEventDispatcher;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 「工單已結案」事件（architecture.md 5.1、9.6）：只在轉為 CLOSED 時發布，提交後發布，發布失敗只記 ERROR。
 * resolution 取該工單最後一次轉為 RESOLVED 的轉移原因。刻意不加 @Transactional：讓 Service 的交易實際 commit。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import({TicketTransitionServiceTest.ClockTestConfig.class, TicketTransitionEventTest.RecordingConfig.class})
class TicketClosedEventTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 8, 10, 0, 0, 123_456_000);

    @Autowired
    private TicketTransitionService service;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private TicketTransitionServiceTest.MutableClock clock;

    @Autowired
    private TicketTransitionEventTest.RecordingPublisher publisher;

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
    void transitionToClosed_publishesOneClosedEvent_withTicketFieldsAndClosedAt() {
        Long id = ticketIn(TicketStatus.RESOLVED);
        MDC.put("requestId", "req-close");

        service.transitionWithoutPermissionCheck(id, TicketStatus.CLOSED, "結案確認", "engineer_a");

        assertThat(publisher.closedEvents).singleElement().satisfies(event -> {
            assertThat(UUID.fromString(event.eventId())).isNotNull();
            assertThat(event.ticketId()).isEqualTo(id);
            assertThat(event.title()).isEqualTo("測試工單");
            assertThat(event.description()).isEqualTo("測試描述");
            assertThat(event.category()).isEqualTo("NETWORK");
            assertThat(event.priority()).isEqualTo(Priority.P2);
            assertThat(event.closedAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
            assertThat(event.requestId()).isEqualTo("req-close");
        });
    }

    /**
     * 其他狀態轉移（含 RESOLVED）都不發布結案事件。工單由 OPEN 經真實轉移到達 from 狀態，
     * 使 PENDING、RESOLVED 所需的停表與歷程紀錄齊備。
     */
    @ParameterizedTest(name = "OPEN -> {0}")
    @MethodSource("pathsWithoutClosing")
    void transitionToOtherStatus_publishesNoClosedEvent(List<TicketStatus> path) {
        Long id = ticketIn(TicketStatus.OPEN);
        for (TicketStatus to : path) {
            service.transitionWithoutPermissionCheck(id, to, "原因", "engineer_a");
        }

        assertThat(publisher.closedEvents).isEmpty();
        assertThat(publisher.events).hasSize(path.size());
    }

    static Stream<Arguments> pathsWithoutClosing() {
        return Stream.of(
                Arguments.of(List.of(TicketStatus.ASSIGNED)),
                Arguments.of(List.of(TicketStatus.ASSIGNED, TicketStatus.PENDING)),
                Arguments.of(List.of(TicketStatus.ASSIGNED, TicketStatus.PENDING, TicketStatus.ASSIGNED)),
                Arguments.of(List.of(TicketStatus.ASSIGNED, TicketStatus.RESOLVED)),
                Arguments.of(List.of(TicketStatus.ASSIGNED, TicketStatus.RESOLVED, TicketStatus.ASSIGNED)));
    }

    /** 同一張工單兩次轉為 RESOLVED：解法取最後一次的原因，之前的原因不採用。 */
    @Test
    void resolution_isReasonOfLastResolvedTransition() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        service.transitionWithoutPermissionCheck(id, TicketStatus.RESOLVED, "第一次解法", "engineer_a");
        clock.set(NOW.plusMinutes(10));
        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, "客戶不滿意", "engineer_a");
        clock.set(NOW.plusMinutes(20));
        service.transitionWithoutPermissionCheck(id, TicketStatus.RESOLVED, "第二次解法", "engineer_a");
        clock.set(NOW.plusMinutes(30));

        service.transitionWithoutPermissionCheck(id, TicketStatus.CLOSED, "結案原因不作為解法", "engineer_a");

        assertThat(publisher.closedEvents).singleElement()
                .satisfies(event -> assertThat(event.resolution()).isEqualTo("第二次解法"));
    }

    /** 最後一次 RESOLVED 的原因為 null：結案事件的 resolution 為 null，事件仍發布。 */
    @Test
    void resolution_isNull_whenLastResolvedReasonIsNull() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        service.transitionWithoutPermissionCheck(id, TicketStatus.RESOLVED, "先前的解法", "engineer_a");
        clock.set(NOW.plusMinutes(10));
        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "engineer_a");
        clock.set(NOW.plusMinutes(20));
        service.transitionWithoutPermissionCheck(id, TicketStatus.RESOLVED, null, "engineer_a");
        clock.set(NOW.plusMinutes(30));

        service.transitionWithoutPermissionCheck(id, TicketStatus.CLOSED, null, "engineer_a");

        assertThat(publisher.closedEvents).singleElement()
                .satisfies(event -> assertThat(event.resolution()).isNull());
    }

    /** 結案事件發布失敗：轉為 CLOSED 已提交，不回滾，只記 ERROR（不含事件內容）。 */
    @Test
    void publishFailure_keepsClosedTransition_andLogsError() {
        Long id = ticketIn(TicketStatus.RESOLVED);
        publisher.failClosedWith(new IllegalStateException("broker-detail-should-not-be-logged"));

        service.transitionWithoutPermissionCheck(id, TicketStatus.CLOSED, null, "engineer_a");

        assertThat(ticketRepository.findById(id).orElseThrow().getStatus()).isEqualTo(TicketStatus.CLOSED);
        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.ERROR);
            assertThat(entry.getFormattedMessage())
                    .contains("ticketId=" + id)
                    .contains("IllegalStateException")
                    .doesNotContain("broker-detail-should-not-be-logged")
                    .doesNotContain("測試描述");
            assertThat(entry.getThrowableProxy()).isNull();
        });
    }

    private Long ticketIn(TicketStatus status) {
        Ticket ticket = new Ticket();
        ticket.setTitle("測試工單");
        ticket.setDescription("測試描述");
        ticket.setCategory("NETWORK");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId("requester-under-test");
        ticket.setStatus(status);
        ticket.setCreatedAt(NOW.minusHours(2));
        return ticketRepository.save(ticket).getId();
    }
}

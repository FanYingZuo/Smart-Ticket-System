package com.smartticket.ticket.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.event.RabbitTicketEventPublisher;
import com.smartticket.ticket.event.TicketClosedEvent;
import com.smartticket.ticket.event.TicketCreatedEvent;
import com.smartticket.ticket.event.TicketEventDispatcher;
import com.smartticket.ticket.event.TicketEventPublisher;
import com.smartticket.ticket.event.TicketReassignedEvent;
import com.smartticket.ticket.event.TicketStatusChangedEvent;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * 「工單已建立」事件的發布時機與失敗隔離（architecture.md 5.2）。
 * 刻意不加 @Transactional：讓建單的交易實際 commit / rollback。
 * 自動分派沿用 main 設定檔（NETWORK → network: 3、4）；VOID 對應到名單中不存在的組別，用來模擬無工程師。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "ticket.assignment.category-teams.VOID=void-team")
@Import({TicketTransitionServiceTest.ClockTestConfig.class, TicketCreatedEventTest.RecordingConfig.class})
class TicketCreatedEventTest {

    // 2026-11-20 為星期五，上班時段內
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 20, 10, 0, 0);
    private static final String REQUESTER = "bbbbbbbb-0000-4000-8000-000000000002";
    private static final String TITLE = "螢幕無法顯示-建單事件測試";
    private static final String DESCRIPTION = "開機後黑屏-建單事件測試描述";

    @Autowired
    private TicketCreationService service;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private TicketTransitionServiceTest.MutableClock clock;

    @Autowired
    private RecordingPublisher publisher;

    @Autowired
    private ObjectMapper objectMapper;

    private ListAppender<ILoggingEvent> logAppender;
    private Logger dispatcherLogger;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
        clock.set(NOW);
        publisher.reset();
        dispatcherLogger = (Logger) LoggerFactory.getLogger(TicketEventDispatcher.class);
        logAppender = new ListAppender<>() {
            @Override
            protected void append(ILoggingEvent event) {
                // 記錄當下就取出 MDC
                event.prepareForDeferredProcessing();
                super.append(event);
            }
        };
        logAppender.start();
        dispatcherLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        dispatcherLogger.detachAppender(logAppender);
        MDC.clear();
    }

    private static TicketCaller caller() {
        return new TicketCaller(REQUESTER, "creator-a", Set.of("EMPLOYEE"), null);
    }

    // ---- 發布內容與時機 ----

    @Test
    void publishesCreatedEventAfterCommit_withTicketFields_andRequestIdFromMdc() {
        MDC.put("requestId", "req-create-1");

        Ticket created = service.create(TITLE, DESCRIPTION, Priority.P2, "NETWORK", caller());

        assertThat(publisher.created()).singleElement().satisfies(event -> {
            assertThat(UUID.fromString(event.eventId()).toString()).isEqualTo(event.eventId());
            assertThat(event.ticketId()).isEqualTo(created.getId());
            assertThat(event.title()).isEqualTo(TITLE);
            assertThat(event.description()).isEqualTo(DESCRIPTION);
            assertThat(event.priority()).isEqualTo(Priority.P2);
            assertThat(event.category()).isEqualTo("NETWORK");
            assertThat(event.requestId()).isEqualTo("req-create-1");
        });
        // 發布當下，另一條連線（只看得到已 commit 的資料）已讀得到工單與分派結果
        assertThat(publisher.rowSeenByOtherConnection).containsEntry("STATUS", "ASSIGNED");
    }

    /** 組別內沒有工程師而維持 OPEN：分派結果不影響是否發布。 */
    @Test
    void ticketStayingOpen_stillPublishesCreatedEvent() {
        Ticket created = service.create(TITLE, null, Priority.P3, "VOID", caller());

        assertThat(ticketRepository.findById(created.getId()).orElseThrow().getStatus())
                .isEqualTo(TicketStatus.OPEN);
        assertThat(publisher.created()).singleElement().satisfies(event -> {
            assertThat(event.ticketId()).isEqualTo(created.getId());
            assertThat(event.description()).isNull();
            assertThat(event.category()).isEqualTo("VOID");
        });
        assertThat(publisher.statusChanged()).isEmpty();
        assertThat(publisher.rowSeenByOtherConnection).containsEntry("STATUS", "OPEN");
    }

    /** 同一個交易內先登記建單事件，提交後比分派產生的狀態轉移事件先送出。 */
    @Test
    void createdEvent_isPublishedBeforeAssignmentStatusChange() {
        Ticket created = service.create(TITLE, DESCRIPTION, Priority.P2, "NETWORK", caller());

        assertThat(publisher.published).hasSize(2);
        assertThat(publisher.published.get(0)).isInstanceOf(TicketCreatedEvent.class);
        assertThat(publisher.published.get(1)).isInstanceOfSatisfying(TicketStatusChangedEvent.class, event -> {
            assertThat(event.ticketId()).isEqualTo(created.getId());
            assertThat(event.toStatus()).isEqualTo(TicketStatus.ASSIGNED);
        });
    }

    @Test
    void requestIdIsNull_whenThereIsNoRequest() {
        service.create(TITLE, DESCRIPTION, Priority.P2, null, caller());

        assertThat(publisher.created()).singleElement()
                .satisfies(event -> assertThat(event.requestId()).isNull());
    }

    @Test
    void eachTicketGetsItsOwnEventId() {
        service.create(TITLE, DESCRIPTION, Priority.P2, null, caller());
        service.create(TITLE, DESCRIPTION, Priority.P3, null, caller());

        assertThat(publisher.created()).extracting(TicketCreatedEvent::eventId).hasSize(2).doesNotHaveDuplicates();
    }

    /** 建單時 Jev 欄位一律為 NULL（未判斷）。 */
    @Test
    void createdTicket_hasNoJevResultYet() {
        Ticket created = service.create(TITLE, DESCRIPTION, Priority.P2, "NETWORK", caller());

        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT difficulty_score, urgency_score, impact_score, "
                + "needs_escalation, security_incident FROM tickets WHERE id = ?", created.getId());
        assertThat(row).hasSize(5);
        assertThat(row.values()).containsOnlyNulls();
    }

    // ---- 失敗與回滾 ----

    @Test
    void forbiddenCreation_publishesNothing() {
        TicketCaller multiple = new TicketCaller(REQUESTER, "creator-a", Set.of("EMPLOYEE", "ADMIN"), null);

        assertThatThrownBy(() -> service.create(TITLE, DESCRIPTION, Priority.P3, null, multiple))
                .isInstanceOf(BusinessException.class);

        assertThat(publisher.attempts).isEmpty();
        assertThat(ticketRepository.count()).isZero();
    }

    /** 事件已在交易內登記，但交易提交失敗（分派寫入違反約束）：整筆回滾，不發布。 */
    @Test
    void creationFailingAtCommit_publishesNothing() {
        jdbcTemplate.execute(
                "ALTER TABLE tickets ADD CONSTRAINT test_reject_assigned_on_create CHECK (status <> 'ASSIGNED')");
        try {
            assertThatThrownBy(() -> service.create(TITLE, DESCRIPTION, Priority.P2, "NETWORK", caller()))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            jdbcTemplate.execute("ALTER TABLE tickets DROP CONSTRAINT test_reject_assigned_on_create");
        }

        assertThat(publisher.attempts).isEmpty();
        assertThat(ticketRepository.count()).isZero();
    }

    /** 外層交易之後才回滾（呼叫端自己的交易）：事件不得送出。 */
    @Test
    void outerTransactionRollback_publishesNothing() {
        transactionTemplate.executeWithoutResult(status -> {
            service.create(TITLE, DESCRIPTION, Priority.P2, "NETWORK", caller());
            status.setRollbackOnly();
        });

        assertThat(publisher.attempts).isEmpty();
        assertThat(ticketRepository.count()).isZero();
    }

    /** 發布失敗：建單照常成功，只記一行 ERROR（eventId、ticketId、例外類型），不含工單內容與例外原文。 */
    @Test
    void publishFailure_doesNotFailCreation_andLogsErrorWithoutTicketContent() {
        publisher.failCreatedWith(new IllegalStateException("broker-detail-should-not-be-logged"));
        MDC.put("requestId", "req-create-fail");

        Ticket created = service.create(TITLE, DESCRIPTION, Priority.P2, "NETWORK", caller());

        Ticket saved = ticketRepository.findById(created.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(TicketStatus.ASSIGNED);
        TicketCreatedEvent attempted = (TicketCreatedEvent) publisher.attempts.get(0);
        // 各事件的發布失敗互不影響：分派的狀態轉移事件照常送出
        assertThat(publisher.statusChanged()).hasSize(1);
        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.ERROR);
            assertThat(entry.getFormattedMessage())
                    .contains("工單已建立事件發布失敗", "Jev", "eventId=" + attempted.eventId(),
                            "ticketId=" + created.getId(), "IllegalStateException")
                    .doesNotContain(TITLE, DESCRIPTION, "broker-detail-should-not-be-logged");
            assertThat(entry.getThrowableProxy()).isNull();
            assertThat(entry.getMDCPropertyMap()).containsEntry("requestId", "req-create-fail");
        });
    }

    /** 以應用程式實際使用的 ObjectMapper 序列化：欄位為約定的 camelCase 名稱。 */
    @Test
    void createdEvent_serializedWithApplicationObjectMapper_hasAgreedCamelCaseFields() throws Exception {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        new RabbitTicketEventPublisher(rabbitTemplate, objectMapper).publish(new TicketCreatedEvent(
                "1b0c7a3e-1111-4222-8333-444455556666", 9L, TITLE, DESCRIPTION, Priority.P1, "NETWORK", "req-1"));

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events"), eq("ticket.created"), captor.capture());
        JsonNode json = objectMapper.readTree(captor.getValue().getBody());
        List<String> fields = new ArrayList<>();
        json.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder(
                "eventId", "ticketId", "title", "description", "priority", "category", "requestId");
        assertThat(json.get("priority").asText()).isEqualTo("P1");
    }

    /** 依發布順序記錄兩種事件，並可指定「工單已建立」事件發布時丟出例外。 */
    static class RecordingPublisher implements TicketEventPublisher {

        /** 成功發布的事件，依發布順序 */
        final List<Object> published = new CopyOnWriteArrayList<>();
        /** 所有發布嘗試（含失敗） */
        final List<Object> attempts = new CopyOnWriteArrayList<>();
        volatile Map<String, Object> rowSeenByOtherConnection;
        private volatile RuntimeException createdFailure;
        private final JdbcTemplate jdbcTemplate;

        RecordingPublisher(JdbcTemplate jdbcTemplate) {
            this.jdbcTemplate = jdbcTemplate;
        }

        void reset() {
            published.clear();
            attempts.clear();
            rowSeenByOtherConnection = null;
            createdFailure = null;
        }

        void failCreatedWith(RuntimeException ex) {
            createdFailure = ex;
        }

        List<TicketCreatedEvent> created() {
            return published.stream().filter(TicketCreatedEvent.class::isInstance)
                    .map(TicketCreatedEvent.class::cast).toList();
        }

        List<TicketStatusChangedEvent> statusChanged() {
            return published.stream().filter(TicketStatusChangedEvent.class::isInstance)
                    .map(TicketStatusChangedEvent.class::cast).toList();
        }

        @Override
        public void publish(TicketStatusChangedEvent event) {
            attempts.add(event);
            published.add(event);
        }

        @Override
        public void publish(TicketReassignedEvent event) {
            attempts.add(event);
            published.add(event);
        }

        @Override
        public void publish(TicketClosedEvent event) {
            attempts.add(event);
            published.add(event);
        }

        @Override
        public void publish(TicketCreatedEvent event) {
            attempts.add(event);
            // 另一條執行緒會取得另一條連線，只讀得到已 commit 的資料
            try {
                rowSeenByOtherConnection = CompletableFuture.supplyAsync(() -> jdbcTemplate.queryForMap(
                        "SELECT status FROM tickets WHERE id = ?", event.ticketId())).get(10, TimeUnit.SECONDS);
            } catch (InterruptedException | ExecutionException | TimeoutException ex) {
                throw new IllegalStateException(ex);
            }
            if (createdFailure != null) {
                throw createdFailure;
            }
            published.add(event);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class RecordingConfig {

        @Bean
        @Primary
        RecordingPublisher createdEventRecordingPublisher(JdbcTemplate jdbcTemplate) {
            return new RecordingPublisher(jdbcTemplate);
        }
    }
}

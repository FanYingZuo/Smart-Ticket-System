package com.smartticket.ticket.jev;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.service.TicketTransitionService;
import com.smartticket.ticket.service.UncheckedTransitions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 寫入 Jev 判斷結果（architecture.md 5.2、5.3、8.1）。
 * 刻意不加 @Transactional：讓 Service 的交易實際 commit，再以 JDBC 讀回資料庫驗證（可區分 NULL 與 false）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class JevResultServiceTest {

    private static final String EVENT_ID = "0b0c7a3e-1111-4222-8333-444455556666";
    private static final Set<String> JEV_COLUMNS = Set.of(
            "NEEDS_ESCALATION", "SECURITY_INCIDENT", "DIFFICULTY_SCORE", "URGENCY_SCORE", "IMPACT_SCORE");

    @Autowired
    private JevResultService service;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private TicketTransitionService transitionService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ApplicationContext context;

    private ListAppender<ILoggingEvent> logAppender;
    private Logger serviceLogger;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
        serviceLogger = (Logger) LoggerFactory.getLogger(JevResultService.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        serviceLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        serviceLogger.detachAppender(logAppender);
    }

    // ---- 寫入 ----

    @Test
    void writesAllFiveFields() {
        Long id = ticketIn(TicketStatus.ASSIGNED);

        boolean written = service.apply(message(id, true, false, "3.50", "4.00", "2.25"));

        assertThat(written).isTrue();
        assertJev(id, true, false, "3.50", "4.00", "2.25");
        // 經 JPA 讀回也一致
        Ticket ticket = ticketRepository.findById(id).orElseThrow();
        assertThat(ticket.getNeedsEscalation()).isTrue();
        assertThat(ticket.getSecurityIncident()).isFalse();
        assertThat(ticket.getDifficultyScore()).isEqualTo(new BigDecimal("3.50"));
        assertThat(ticket.getUrgencyScore()).isEqualTo(new BigDecimal("4.00"));
        assertThat(ticket.getImpactScore()).isEqualTo(new BigDecimal("2.25"));
    }

    /** 只更新五個 Jev 欄位：狀態、SLA 欄位、version、updated_at 都不變，也不寫轉移歷程。 */
    @Test
    void onlyJevColumnsChange_versionUpdatedAtAndHistoryUntouched() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        Map<String, Object> before = row(id);
        int historyBefore = historyCount(id);

        service.apply(message(id, true, true, "1.00", "5.00", "3.00"));

        Map<String, Object> after = row(id);
        assertThat(after.get("VERSION")).isEqualTo(before.get("VERSION"));
        assertThat(after.get("UPDATED_AT")).isEqualTo(before.get("UPDATED_AT"));
        assertThat(withoutJev(after)).isEqualTo(withoutJev(before));
        assertThat(historyCount(id)).isEqualTo(historyBefore);
        assertThat(pauseCount(id)).isZero();
    }

    /** 未判斷存 NULL，與 false 區分（architecture.md 6.3）。 */
    @Test
    void nullItems_areStoredAsNull_distinctFromFalse() {
        Long id = ticketIn(TicketStatus.ASSIGNED);

        service.apply(message(id, null, false, null, "2.00", null));

        assertJev(id, null, false, null, "2.00", null);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tickets WHERE id = ? AND needs_escalation IS NULL", Integer.class, id))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tickets WHERE id = ? AND security_incident = FALSE", Integer.class, id))
                .isEqualTo(1);
    }

    /** 後到的結果直接覆寫，null 也照寫（不保留先前的值）。 */
    @Test
    void laterResult_overwritesEarlierOne_includingNulls() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        service.apply(message(id, true, true, "4.00", "4.00", "4.00"));

        service.apply(message(id, false, null, null, "1.50", null));

        assertJev(id, false, null, null, "1.50", null);
    }

    @Test
    void duplicateMessage_isIdempotent() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        JevResultMessage message = message(id, true, false, "3.33", "2.00", "4.44");
        service.apply(message);
        Map<String, Object> afterFirst = row(id);

        boolean second = service.apply(message);

        assertThat(second).isTrue();
        assertThat(row(id)).isEqualTo(afterFirst);
        assertThat(logAppender.list).extracting(ILoggingEvent::getLevel).containsOnly(Level.INFO);
    }

    @Test
    void writtenResult_isLoggedWithTicketIdAndEventIdOnly() {
        Long id = ticketIn(TicketStatus.ASSIGNED);

        service.apply(message(id, true, false, "3.50", "4.00", "2.25"));

        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.INFO);
            assertThat(entry.getFormattedMessage()).contains("ticketId=" + id, "eventId=" + EVENT_ID)
                    .doesNotContain("3.50", "4.00", "2.25", "true", "false");
        });
    }

    // ---- 分數範圍與四捨五入 ----

    /** 先以原值檢查 1.00～5.00（含邊界），範圍內才以 HALF_UP 四捨五入到兩位小數。 */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(nullValues = "NULL", value = {
            "1.00, 1.00",
            "5.00, 5.00",
            "1, 1.00",
            "5, 5.00",
            "3.5, 3.50",
            "3.454, 3.45",
            "3.455, 3.46",
            "1.004, 1.00",
            "4.995, 5.00",
            "4.9999999999999999999, 5.00",
            "0.99, NULL",
            "5.01, NULL",
            "0.995, NULL",
            "5.004, NULL",
            "5.0000000000000000001, NULL",
            "0, NULL",
            "-3, NULL",
            "100, NULL"})
    void scoreRange_isCheckedOnRawValue_thenRoundedHalfUp(String raw, String stored) {
        Long id = ticketIn(TicketStatus.ASSIGNED);

        service.apply(message(id, true, false, raw, raw, raw));

        assertJev(id, true, false, stored, stored, stored);
    }

    @Test
    void outOfRangeScore_isStoredAsNull_withWarn_andOtherFieldsAreWritten() {
        Long id = ticketIn(TicketStatus.ASSIGNED);

        boolean written = service.apply(message(id, true, true, "0.99", "3.00", "5.01"));

        assertThat(written).isTrue();
        assertJev(id, true, true, null, "3.00", null);
        List<String> warnings = messagesAt(Level.WARN);
        assertThat(warnings).hasSize(2).allSatisfy(text -> assertThat(text)
                .contains("ticketId=" + id, "eventId=" + EVENT_ID)
                // 不記收到的數值
                .doesNotContain("0.99", "5.01"));
        assertThat(warnings.get(0)).contains("difficultyScore");
        assertThat(warnings.get(1)).contains("impactScore");
    }

    // ---- 找不到工單 ----

    @Test
    void unknownTicket_isDiscardedWithWarn_withoutException() {
        boolean written = service.apply(message(999_999L, true, true, "3.00", "3.00", "3.00"));

        assertThat(written).isFalse();
        assertThat(ticketRepository.count()).isZero();
        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.WARN);
            assertThat(entry.getFormattedMessage())
                    .contains("找不到工單", "ticketId=999999", "eventId=" + EVENT_ID);
        });
    }

    // ---- 不覆寫（lost update）----

    /**
     * 轉移先讀到工單（Jev 欄位為 NULL）→ Jev 結果在另一個交易寫入並提交 → 轉移才提交。
     * 轉移照常成功（Jev 寫入不遞增 version，不會造成樂觀鎖衝突），且提交時不會把 Jev 欄位覆寫回 NULL。
     */
    @Test
    void transitionCommittedAfterJevWrite_succeeds_andKeepsJevFields() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        long versionBefore = versionOf(id);
        TransactionTemplate transition = new TransactionTemplate(transactionManager);
        TransactionTemplate separate = new TransactionTemplate(transactionManager);
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        transition.executeWithoutResult(status -> {
            Ticket loaded = UncheckedTransitions.apply(transitionService, id, TicketStatus.PENDING,
                    "等待使用者回覆", "engineer_a");
            // 轉移讀到的是 Jev 寫入前的工單；狀態變更在提交時才寫出
            assertThat(loaded.getNeedsEscalation()).isNull();
            assertThat(loaded.getDifficultyScore()).isNull();
            separate.executeWithoutResult(inner ->
                    service.apply(message(id, true, true, "4.25", "3.00", "2.00")));
        });

        assertThat(row(id).get("STATUS")).isEqualTo("PENDING");
        assertThat(versionOf(id)).isEqualTo(versionBefore + 1);
        assertThat(historyCount(id)).isEqualTo(1);
        assertThat(pauseCount(id)).isEqualTo(1);
        assertJev(id, true, true, "4.25", "3.00", "2.00");
    }

    /** 讀到 Jev 寫入前的工單，之後以該物件儲存其他欄位（例如轉派）：Jev 欄位仍保留。 */
    @Test
    void staleTicketSavedAfterJevWrite_keepsJevFields() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        Ticket stale = ticketRepository.findById(id).orElseThrow();
        service.apply(message(id, false, true, "2.00", "2.50", "3.00"));

        stale.setAssignedTeam("network");
        ticketRepository.save(stale);

        assertThat(row(id).get("ASSIGNED_TEAM")).isEqualTo("network");
        assertJev(id, false, true, "2.00", "2.50", "3.00");
    }

    /** 測試設定關閉 ticket.events.enabled：不建立監聽器，也不宣告佇列。 */
    @Test
    void eventsDisabled_noListenerAndNoQueueDeclarations() {
        assertThat(context.getBean(RabbitListenerEndpointRegistry.class)
                .getListenerContainer(JevResultTopology.LISTENER_ID)).isNull();
        assertThat(context.getBeansOfType(JevResultListener.class)).isEmpty();
        assertThat(context.getBeansOfType(Declarables.class)).isEmpty();
        // 處理邏輯（Service 層）不依賴 RabbitMQ，仍可使用
        assertThat(context.getBeansOfType(JevResultHandler.class)).hasSize(1);
    }

    // ---- 輔助方法 ----

    private Long ticketIn(TicketStatus status) {
        Ticket ticket = new Ticket();
        ticket.setTitle("Jev 測試工單");
        ticket.setDescription("Jev 測試描述");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId("requester-under-test");
        ticket.setAssignedTeam("general");
        ticket.setAssigneeId(1L);
        ticket.setStatus(status);
        return ticketRepository.save(ticket).getId();
    }

    private static JevResultMessage message(long ticketId, Boolean needsEscalation, Boolean securityIncident,
                                            String difficulty, String urgency, String impact) {
        return new JevResultMessage(EVENT_ID, ticketId, needsEscalation, securityIncident,
                decimal(difficulty), decimal(urgency), decimal(impact));
    }

    private static BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    /** 以 equals 比對：同時確認存入的是兩位小數。 */
    private void assertJev(Long id, Boolean needsEscalation, Boolean securityIncident,
                           String difficulty, String urgency, String impact) {
        Map<String, Object> row = row(id);
        assertThat(row.get("NEEDS_ESCALATION")).isEqualTo(needsEscalation);
        assertThat(row.get("SECURITY_INCIDENT")).isEqualTo(securityIncident);
        assertThat(row.get("DIFFICULTY_SCORE")).isEqualTo(decimal(difficulty));
        assertThat(row.get("URGENCY_SCORE")).isEqualTo(decimal(urgency));
        assertThat(row.get("IMPACT_SCORE")).isEqualTo(decimal(impact));
    }

    private Map<String, Object> row(Long id) {
        return jdbcTemplate.queryForMap("SELECT * FROM tickets WHERE id = ?", id);
    }

    private static Map<String, Object> withoutJev(Map<String, Object> row) {
        Map<String, Object> copy = new HashMap<>(row);
        copy.keySet().removeAll(JEV_COLUMNS);
        return copy;
    }

    private long versionOf(Long id) {
        return jdbcTemplate.queryForObject("SELECT version FROM tickets WHERE id = ?", Long.class, id);
    }

    private int historyCount(Long id) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM status_transitions WHERE ticket_id = ?", Integer.class, id);
    }

    private int pauseCount(Long id) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pause_histories WHERE ticket_id = ?", Integer.class, id);
    }

    private List<String> messagesAt(Level level) {
        return logAppender.list.stream().filter(entry -> entry.getLevel() == level)
                .map(ILoggingEvent::getFormattedMessage).toList();
    }
}

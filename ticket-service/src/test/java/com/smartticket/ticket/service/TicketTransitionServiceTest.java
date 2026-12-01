package com.smartticket.ticket.service;

import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.entity.PauseHistory;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.repository.PauseHistoryRepository;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** 刻意不加 @Transactional：讓 Service 的交易實際 commit / rollback，再讀回資料庫驗證。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TicketTransitionServiceTest.ClockTestConfig.class)
class TicketTransitionServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 20, 17, 30, 15, 123_456_000);

    /** 測試端獨立列出 architecture.md 3.2 允許的轉移，不引用正式程式的規則表。 */
    private static final Map<TicketStatus, Set<TicketStatus>> ALLOWED = Map.of(
            TicketStatus.OPEN, Set.of(TicketStatus.ASSIGNED),
            TicketStatus.ASSIGNED, Set.of(TicketStatus.PENDING, TicketStatus.RESOLVED),
            TicketStatus.PENDING, Set.of(TicketStatus.ASSIGNED, TicketStatus.RESOLVED),
            TicketStatus.RESOLVED, Set.of(TicketStatus.CLOSED, TicketStatus.ASSIGNED),
            TicketStatus.CLOSED, Set.of());

    @Autowired
    private TicketTransitionService service;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private PauseHistoryRepository pauseHistoryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MutableClock clock;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
        clock.set(NOW);
    }

    static Stream<Arguments> allowedCombinations() {
        return combinations(true);
    }

    static Stream<Arguments> rejectedCombinations() {
        return combinations(false);
    }

    private static Stream<Arguments> combinations(boolean allowed) {
        return Arrays.stream(TicketStatus.values()).flatMap(from ->
                Arrays.stream(TicketStatus.values())
                        .filter(to -> ALLOWED.get(from).contains(to) == allowed)
                        .map(to -> Arguments.of(from, to)));
    }

    @Test
    void combinationsCoverWholeMatrix() {
        assertThat(allowedCombinations()).hasSize(7);
        assertThat(rejectedCombinations()).hasSize(18);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("allowedCombinations")
    void allowedTransition_updatesStatusAndWritesHistory(TicketStatus from, TicketStatus to) {
        Long id = ticketIn(from);
        List<StatusTransition> before = histories(id);

        Ticket result = service.transitionWithoutPermissionCheck(id, to, "處理原因", "engineer_a");

        assertThat(result.getStatus()).isEqualTo(to);
        assertThat(statusOf(id)).isEqualTo(to);
        List<StatusTransition> after = histories(id);
        assertThat(after).hasSize(before.size() + 1);
        StatusTransition written = after.get(after.size() - 1);
        assertThat(written.getFromStatus()).isEqualTo(from);
        assertThat(written.getToStatus()).isEqualTo(to);
        assertThat(written.getChangedBy()).isEqualTo("engineer_a");
        assertThat(written.getChangedAt()).isEqualTo(NOW);
        assertThat(written.getReason()).isEqualTo("處理原因");
        assertThat(written.getTicket().getId()).isEqualTo(id);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("rejectedCombinations")
    void rejectedTransition_keepsStatusAndHistory(TicketStatus from, TicketStatus to) {
        Long id = ticketIn(from);
        List<Long> historyIds = historyIds(id);

        assertRejected(id, to, ErrorCode.INVALID_STATUS_TRANSITION);

        assertThat(statusOf(id)).isEqualTo(from);
        assertThat(historyIds(id)).isEqualTo(historyIds);
    }

    @Test
    void reasonIsOptional() {
        Long id = ticketIn(TicketStatus.OPEN);

        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "SYSTEM");

        assertThat(histories(id)).singleElement()
                .satisfies(history -> assertThat(history.getReason()).isNull());
    }

    @Test
    void unknownTicket_isNotFound() {
        assertRejected(999_999L, TicketStatus.ASSIGNED, ErrorCode.TICKET_NOT_FOUND);
        assertThat(statusTransitionRepository.count()).isZero();
    }

    /**
     * 只有首次 Open → Assigned、進入 Resolved、重開這三種轉移會寫回應與解決欄位；
     * 其餘轉移（進出 Pending、結案）不得更動這些欄位，due time 也不在轉移時重算。
     * paused_minutes 只有離開 Pending 時累加，進入 Pending 與結案不變。
     * 詳細的 SLA 判定與停表歷程見 TicketSlaTransitionTest。
     */
    @ParameterizedTest(name = "{0} -> {1}，paused_minutes={2}")
    @MethodSource("transitionsWithoutSlaEvent")
    void transitionsWithoutSlaEvent_leaveSlaFieldsUntouched(TicketStatus from, TicketStatus to,
                                                            long expectedPausedMinutes) {
        Long id = ticketIn(from);
        Ticket seeded = ticketRepository.findById(id).orElseThrow();
        seeded.setResponseDueAt(NOW.minusMinutes(5));
        seeded.setResolutionDueAt(NOW.plusHours(3));
        seeded.setRespondedAt(from == TicketStatus.PENDING ? null : NOW.minusMinutes(30));
        seeded.setResponseBreached(from == TicketStatus.PENDING ? null : Boolean.TRUE);
        seeded.setResolvedAt(from == TicketStatus.RESOLVED ? NOW.minusHours(1) : null);
        seeded.setResolutionBreached(from == TicketStatus.RESOLVED ? Boolean.FALSE : null);
        seeded.setPausedMinutes(42L);
        ticketRepository.save(seeded);
        Ticket before = ticketRepository.findById(id).orElseThrow();

        service.transitionWithoutPermissionCheck(id, to, null, "engineer_a");

        Ticket after = ticketRepository.findById(id).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(to);
        assertThat(after.getResponseDueAt()).isEqualTo(before.getResponseDueAt());
        assertThat(after.getResolutionDueAt()).isEqualTo(before.getResolutionDueAt());
        // PENDING -> ASSIGNED 不是首次 Open -> Assigned，即使 responded_at 為 NULL 也不寫入
        assertThat(after.getRespondedAt()).isEqualTo(before.getRespondedAt());
        assertThat(after.getResponseBreached()).isEqualTo(before.getResponseBreached());
        assertThat(after.getResolvedAt()).isEqualTo(before.getResolvedAt());
        assertThat(after.getResolutionBreached()).isEqualTo(before.getResolutionBreached());
        assertThat(after.getPausedMinutes()).isEqualTo(expectedPausedMinutes);
        assertThat(after.getCreatedAt()).isEqualTo(before.getCreatedAt());
    }

    static Stream<Arguments> transitionsWithoutSlaEvent() {
        return Stream.of(
                Arguments.of(TicketStatus.ASSIGNED, TicketStatus.PENDING, 42L),
                // 原值 42 加上這段停表（NOW 為週五 17:30，停表從一小時前開始，全在工作時段內）
                Arguments.of(TicketStatus.PENDING, TicketStatus.ASSIGNED, 102L),
                Arguments.of(TicketStatus.RESOLVED, TicketStatus.CLOSED, 42L));
    }

    // ---- 重開期限 ----

    @Test
    void reopen_atExactly168Hours_isAllowed() {
        Long id = resolvedThroughService();
        clock.set(NOW.plusHours(168));

        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, "問題復發", "engineer_a");

        assertThat(statusOf(id)).isEqualTo(TicketStatus.ASSIGNED);
    }

    @Test
    void reopen_oneMicrosecondOver168Hours_isRejected() {
        Long id = resolvedThroughService();
        List<Long> historyIds = historyIds(id);
        clock.set(NOW.plusHours(168).plus(1, ChronoUnit.MICROS));

        assertRejected(id, TicketStatus.ASSIGNED, ErrorCode.REOPEN_WINDOW_EXPIRED);

        assertThat(statusOf(id)).isEqualTo(TicketStatus.RESOLVED);
        assertThat(historyIds(id)).isEqualTo(historyIds);
    }

    /** 時鐘精度高於資料庫時（奈秒），同一個瞬間仍視為剛好 168 小時。 */
    @Test
    void reopen_boundaryIsStableWithSubMicrosecondClock() {
        clock.set(NOW.plusNanos(900));
        Long id = resolvedThroughService();
        clock.set(NOW.plusHours(168).plusNanos(900));

        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "engineer_a");

        assertThat(statusOf(id)).isEqualTo(TicketStatus.ASSIGNED);
    }

    @Test
    void closing_isNotLimitedByReopenWindow() {
        Long id = resolvedThroughService();
        clock.set(NOW.plusDays(30));

        service.transitionWithoutPermissionCheck(id, TicketStatus.CLOSED, null, "SYSTEM");

        assertThat(statusOf(id)).isEqualTo(TicketStatus.CLOSED);
    }

    @Test
    void reopen_countsFromLatestResolvedRecord() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        LocalDateTime latest = NOW.minusHours(10);
        // 刻意先寫入較新的紀錄，確認依 changedAt 而不是寫入順序或 id 取最近一次
        addHistory(id, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, latest);
        addHistory(id, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, NOW.minusDays(30));
        setStatus(id, TicketStatus.RESOLVED);
        clock.set(latest.plusHours(168));

        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "engineer_a");

        assertThat(statusOf(id)).isEqualTo(TicketStatus.ASSIGNED);
    }

    @Test
    void reopen_windowRestartsAfterResolvingAgain() {
        Long id = resolvedThroughService();
        clock.set(NOW.plusHours(100));
        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "engineer_a");
        service.transitionWithoutPermissionCheck(id, TicketStatus.RESOLVED, null, "engineer_a");

        // 距第一次 Resolved 已 268 小時，距最近一次剛好 168 小時
        clock.set(NOW.plusHours(268));
        service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "engineer_a");
        service.transitionWithoutPermissionCheck(id, TicketStatus.RESOLVED, null, "engineer_a");

        clock.set(NOW.plusHours(268 + 168).plusSeconds(1));
        assertRejected(id, TicketStatus.ASSIGNED, ErrorCode.REOPEN_WINDOW_EXPIRED);
    }

    /** 只看歷程中的 Resolved 紀錄，不看 resolved_at，也不看其他較新的歷程。 */
    @Test
    void reopen_usesHistoryRatherThanResolvedAtOrOtherRecords() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        addHistory(id, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, NOW.minusHours(169));
        addHistory(id, TicketStatus.OPEN, TicketStatus.ASSIGNED, NOW.minusHours(1));
        Ticket ticket = ticketRepository.findById(id).orElseThrow();
        ticket.setStatus(TicketStatus.RESOLVED);
        ticket.setResolvedAt(NOW.minusHours(1));
        ticketRepository.save(ticket);

        assertRejected(id, TicketStatus.ASSIGNED, ErrorCode.REOPEN_WINDOW_EXPIRED);
    }

    @Test
    void reopen_ignoresResolvedRecordsOfOtherTickets() {
        Long expired = ticketIn(TicketStatus.ASSIGNED);
        addHistory(expired, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, NOW.minusHours(200));
        setStatus(expired, TicketStatus.RESOLVED);
        ticketIn(TicketStatus.RESOLVED);

        assertRejected(expired, TicketStatus.ASSIGNED, ErrorCode.REOPEN_WINDOW_EXPIRED);
    }

    @Test
    void reopen_withoutResolvedHistory_isNotAllowed() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        setStatus(id, TicketStatus.RESOLVED);

        assertThatThrownBy(() -> service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "engineer_a"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(statusOf(id)).isEqualTo(TicketStatus.RESOLVED);
        assertThat(histories(id)).isEmpty();
    }

    // ---- 交易 ----

    @Test
    void historyWriteFailure_keepsStatus() {
        Long id = ticketIn(TicketStatus.OPEN);

        // changed_by 超過欄位長度，讓歷程寫入失敗
        assertThatThrownBy(() -> service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "x".repeat(256)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(statusOf(id)).isEqualTo(TicketStatus.OPEN);
        assertThat(histories(id)).isEmpty();
        // SLA 欄位與狀態、歷程在同一個交易，一併回復
        Ticket reloaded = ticketRepository.findById(id).orElseThrow();
        assertThat(reloaded.getRespondedAt()).isNull();
        assertThat(reloaded.getResponseBreached()).isNull();
    }

    /** 進入 Resolved 的歷程寫入失敗時，resolved_at、逾期結果與重算的停表分鐘都不得留下。 */
    @Test
    void historyWriteFailure_rollsBackResolutionFields() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        Ticket seeded = ticketRepository.findById(id).orElseThrow();
        seeded.setPausedMinutes(7L);
        ticketRepository.save(seeded);

        assertThatThrownBy(() -> service.transitionWithoutPermissionCheck(id, TicketStatus.RESOLVED, null, "x".repeat(256)))
                .isInstanceOf(DataIntegrityViolationException.class);

        Ticket reloaded = ticketRepository.findById(id).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(reloaded.getResolvedAt()).isNull();
        assertThat(reloaded.getResolutionBreached()).isNull();
        assertThat(reloaded.getPausedMinutes()).isEqualTo(7L);
    }

    /** 歷程先寫入、工單狀態到 commit 時才更新失敗：歷程也必須一併回復。 */
    @Test
    void statusUpdateFailure_rollsBackHistory() {
        Long id = ticketIn(TicketStatus.OPEN);
        jdbcTemplate.execute(
                "ALTER TABLE tickets ADD CONSTRAINT test_reject_assigned CHECK (status <> 'ASSIGNED')");
        try {
            assertThatThrownBy(() -> service.transitionWithoutPermissionCheck(id, TicketStatus.ASSIGNED, null, "SYSTEM"))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            jdbcTemplate.execute("ALTER TABLE tickets DROP CONSTRAINT test_reject_assigned");
        }

        assertThat(statusOf(id)).isEqualTo(TicketStatus.OPEN);
        assertThat(histories(id)).isEmpty();
    }

    // ---- 輔助方法 ----

    /** 建立指定狀態的工單；RESOLVED 另補一筆仍在重開期限內的歷程，PENDING 另補一筆未結束的停表紀錄。 */
    private Long ticketIn(TicketStatus status) {
        Ticket ticket = new Ticket();
        ticket.setTitle("測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId("requester-under-test");
        ticket.setStatus(status);
        // 建單時間對齊測試時鐘，避免 SLA 判定以真實時間為起點
        ticket.setCreatedAt(NOW.minusHours(2));
        Long id = ticketRepository.save(ticket).getId();
        if (status == TicketStatus.RESOLVED) {
            addHistory(id, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, NOW.minusHours(1));
        }
        if (status == TicketStatus.PENDING) {
            PauseHistory pause = new PauseHistory();
            pause.setTicket(ticketRepository.getReferenceById(id));
            pause.setEnteredAt(NOW.minusHours(1));
            pauseHistoryRepository.save(pause);
        }
        return id;
    }

    /** 經由 Service 走到 RESOLVED，Resolved 時間為目前的測試時鐘。 */
    private Long resolvedThroughService() {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        service.transitionWithoutPermissionCheck(id, TicketStatus.RESOLVED, null, "engineer_a");
        return id;
    }

    private void setStatus(Long id, TicketStatus status) {
        Ticket ticket = ticketRepository.findById(id).orElseThrow();
        ticket.setStatus(status);
        ticketRepository.save(ticket);
    }

    private void addHistory(Long ticketId, TicketStatus from, TicketStatus to, LocalDateTime at) {
        StatusTransition history = new StatusTransition();
        history.setTicket(ticketRepository.getReferenceById(ticketId));
        history.setFromStatus(from);
        history.setToStatus(to);
        history.setChangedBy("seed");
        history.setChangedAt(at);
        statusTransitionRepository.save(history);
    }

    private void assertRejected(Long id, TicketStatus to, ErrorCode expected) {
        BusinessException ex = catchThrowableOfType(
                () -> service.transitionWithoutPermissionCheck(id, to, null, "engineer_a"), BusinessException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getErrorCode()).isEqualTo(expected);
    }

    private TicketStatus statusOf(Long id) {
        return ticketRepository.findById(id).orElseThrow().getStatus();
    }

    private List<StatusTransition> histories(Long ticketId) {
        return statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(ticketId);
    }

    private List<Long> historyIds(Long ticketId) {
        return histories(ticketId).stream().map(StatusTransition::getId).toList();
    }

    /** 可由測試調整時間的時鐘，時區與正式環境一樣固定為 Asia/Taipei。 */
    static class MutableClock extends Clock {

        private final ZoneId zone = BusinessTimeZone.ZONE;
        private Instant instant = Instant.EPOCH;

        void set(LocalDateTime time) {
            instant = time.atZone(zone).toInstant();
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId other) {
            return Clock.fixed(instant, other);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockTestConfig {

        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock();
        }
    }
}

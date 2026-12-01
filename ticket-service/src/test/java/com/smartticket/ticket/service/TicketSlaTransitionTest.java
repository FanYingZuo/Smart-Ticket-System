package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.PauseHistory;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.repository.PauseHistoryRepository;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.IncorrectResultSizeDataAccessException;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 轉移時寫入的 SLA 欄位與逾期判定（architecture.md 3.2、3.3、8.1）。
 * <p>
 * 範例日曆（測試自訂，不代表實際行事曆）：休假日 2026-12-02（週三）、補班日 2026-12-05（週六）。
 * 參考：2026-11-27 週五、11-28/29 週末、11-30 週一、12-04 週五、12-07 週一。
 * 資料庫保存到微秒，因此「超過時限」以多 1 微秒驗證。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "ticket.sla.calendar.holidays=2026-12-02",
        "ticket.sla.calendar.makeup-workdays=2026-12-05"})
@Import(TicketTransitionServiceTest.ClockTestConfig.class)
class TicketSlaTransitionTest {

    @Autowired
    private TicketTransitionService service;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private PauseHistoryRepository pauseHistoryRepository;

    @Autowired
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private TicketTransitionServiceTest.MutableClock clock;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
    }

    // ---- 回應計時 ----

    @ParameterizedTest(name = "{0} 建單 {1}，回應 {2}，逾期={3}")
    @CsvSource({
            // P1：日曆 15 分鐘，剛好等於算達成
            "P1, 2026-11-30T10:00, 2026-11-30T10:15, false",
            "P1, 2026-11-30T10:00, 2026-11-30T10:15:00.000001, true",
            // P1：日曆時間，週末與下班照算
            "P1, 2026-11-28T10:00, 2026-11-28T10:16, true",
            "P1, 2026-11-30T23:50, 2026-12-01T00:05, false",
            // P2：日曆 60 分鐘，下班時間照算
            "P2, 2026-11-27T17:30, 2026-11-27T18:30, false",
            "P2, 2026-11-27T17:30, 2026-11-27T18:30:00.000001, true",
            // P2：休假日也照算日曆時間
            "P2, 2026-12-02T10:00, 2026-12-02T11:01, true",
            // P3：工作 540 分鐘；週五 17:00 到週一 17:00 = 60 + 480
            "P3, 2026-11-27T17:00, 2026-11-30T17:00, false",
            "P3, 2026-11-27T17:00, 2026-11-30T17:00:00.000001, true",
            // P3：建單在下班後，從下一個工作時段起算
            "P3, 2026-11-30T20:00, 2026-12-01T18:00, false",
            // P3 休假日：週二 17:00 到週四 17:00，週三不計 = 60 + 480（沒有休假日則為 1080）
            "P3, 2026-12-01T17:00, 2026-12-03T17:00, false",
            // P3 補班日：週五 17:00 到週一 10:00，週六照算 = 60 + 540 + 60（沒有補班日則為 120）
            "P3, 2026-12-04T17:00, 2026-12-07T10:00, true"})
    void openToAssigned_writesRespondedAtAndJudgesResponse(Priority priority, String createdAt,
                                                           String respondedAt, boolean expectedBreached) {
        Long id = openTicket(priority, at(createdAt));

        transitionAt(id, TicketStatus.ASSIGNED, respondedAt);

        Ticket ticket = reload(id);
        assertThat(ticket.getRespondedAt()).isEqualTo(at(respondedAt));
        assertThat(ticket.getResponseBreached()).isEqualTo(expectedBreached);
        assertThat(ticket.getResolvedAt()).isNull();
        assertThat(ticket.getResolutionBreached()).isNull();
    }

    // ---- 解決計時 ----

    @ParameterizedTest(name = "{0} 建單 {1}，解決 {2}，逾期={3}")
    @CsvSource({
            // P1：工作 240 分鐘
            "P1, 2026-11-30T09:00, 2026-11-30T13:00, false",
            "P1, 2026-11-30T09:00, 2026-11-30T13:00:00.000001, true",
            // P1 跨夜：週一 17:00 到週二 12:00 = 60 + 180
            "P1, 2026-11-30T17:00, 2026-12-01T12:00, false",
            "P1, 2026-11-30T17:00, 2026-12-01T12:00:00.000001, true",
            // P2：architecture.md 6.1 例子，週五 17:59 到週一 17:59 剛好 540
            "P2, 2026-11-27T17:59, 2026-11-30T17:59, false",
            "P2, 2026-11-27T17:59, 2026-11-30T17:59:00.000001, true",
            // P3：工作 2700 分鐘（週一到下週一，期間無範例日期）
            "P3, 2026-12-07T09:00, 2026-12-11T18:00, false",
            "P3, 2026-12-07T09:00, 2026-12-14T09:00:00.000001, true",
            // P2 休假日：週二 17:00 到週四 17:00，週三不計 = 540（沒有休假日則為 1080）
            "P2, 2026-12-01T17:00, 2026-12-03T17:00, false",
            // P2 補班日：週五 17:00 到週一 10:00 = 660（沒有補班日則為 120）
            "P2, 2026-12-04T17:00, 2026-12-07T10:00, true",
            // P3 兩者並用：週三休假、週六補班，週六 18:00 剛好 2700
            "P3, 2026-11-30T09:00, 2026-12-05T18:00, false",
            "P3, 2026-11-30T09:00, 2026-12-07T09:00:00.000001, true"})
    void enterResolved_writesResolvedAtAndJudgesResolution(Priority priority, String createdAt,
                                                           String resolvedAt, boolean expectedBreached) {
        Long id = openTicket(priority, at(createdAt));
        transitionAt(id, TicketStatus.ASSIGNED, createdAt);

        transitionAt(id, TicketStatus.RESOLVED, resolvedAt);

        Ticket ticket = reload(id);
        assertThat(ticket.getResolvedAt()).isEqualTo(at(resolvedAt));
        assertThat(ticket.getResolutionBreached()).isEqualTo(expectedBreached);
    }

    /**
     * Pending → Resolved 同樣寫入 resolved_at、做逾期判定：先結束目前這段停表，
     * 再依全部 pause_histories 重算 paused_minutes（覆蓋舊值），最後判定。
     */
    @Test
    void pendingToResolved_writesResolutionFields() {
        Long id = openTicket(Priority.P1, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");
        addPause(id, "2026-11-30T09:10", "2026-11-30T09:40");
        transitionAt(id, TicketStatus.PENDING, "2026-11-30T10:00");
        setPausedMinutes(id, 999L);

        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T14:00");

        Ticket ticket = reload(id);
        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.RESOLVED);
        assertThat(ticket.getResolvedAt()).isEqualTo(at("2026-11-30T14:00"));
        // 先前的 30 分鐘 + 最後一段 240 分鐘，覆蓋舊值
        assertThat(ticket.getPausedMinutes()).isEqualTo(270L);
        // 耗時 300 − 270 = 30；若漏扣最後一段（300 − 30 = 270）就會誤判逾期
        assertThat(ticket.getResolutionBreached()).isFalse();
        assertThat(pauses(id)).extracting(PauseHistory::getExitedAt)
                .containsExactly(at("2026-11-30T09:40"), at("2026-11-30T14:00"));
    }

    /** 扣掉最後一段停表後仍以 P1 的 240 分鐘為界。 */
    @ParameterizedTest(name = "進入 Pending {0}，停表 {1} 分鐘，逾期={2}")
    @CsvSource({
            // 耗時 360 − 停表 120 = 240，剛好達成
            "2026-11-30T13:00, 120, false",
            // 耗時 360 − 停表 119 = 241
            "2026-11-30T13:01, 119, true"})
    void pendingToResolved_lastPauseDecidesBreach(String pendingAt, long expectedPaused,
                                                  boolean expectedBreached) {
        Long id = openTicket(Priority.P1, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");
        transitionAt(id, TicketStatus.PENDING, pendingAt);

        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T15:00");

        Ticket ticket = reload(id);
        assertThat(ticket.getPausedMinutes()).isEqualTo(expectedPaused);
        assertThat(ticket.getResolutionBreached()).isEqualTo(expectedBreached);
    }

    // ---- 停表 ----

    @ParameterizedTest(name = "解決 {0}，逾期={1}")
    @CsvSource({
            // 週一 09:00 到週二 12:00 = 720，扣停表 240 = 480
            "2026-12-01T12:00, false",
            // 780 − 240 = 540，剛好達成（不扣停表就會逾期）
            "2026-12-01T13:00, false",
            "2026-12-01T13:00:00.000001, true"})
    void resolution_deductsEndedPauses(String resolvedAt, boolean expectedBreached) {
        Long id = openTicket(Priority.P2, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");
        // 週一 10:00–12:00 = 120；週一 17:00 到週二 10:00 = 60 + 60 = 120
        addPause(id, "2026-11-30T10:00", "2026-11-30T12:00");
        addPause(id, "2026-11-30T17:00", "2026-12-01T10:00");

        transitionAt(id, TicketStatus.RESOLVED, resolvedAt);

        Ticket ticket = reload(id);
        assertThat(ticket.getPausedMinutes()).isEqualTo(240L);
        assertThat(ticket.getResolutionBreached()).isEqualTo(expectedBreached);
    }

    /** 進入 Resolved 時以當下日曆依 pause_histories 重算並寫回，覆蓋舊值（例如補登的停班日）。 */
    @Test
    void enterResolved_recalculatesPausedMinutesWithCurrentCalendar() {
        Long id = openTicket(Priority.P3, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");
        // 週二 17:00 到週四 10:00：舊日曆（沒有週三休假）為 660，以目前日曆為 120
        addPause(id, "2026-12-01T17:00", "2026-12-03T10:00");
        setPausedMinutes(id, 660L);

        transitionAt(id, TicketStatus.RESOLVED, "2026-12-03T11:00");

        assertThat(reload(id).getPausedMinutes()).isEqualTo(120L);
    }

    @Test
    void enterResolved_floorsEachPauseToWholeMinutes() {
        Long id = openTicket(Priority.P1, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");
        // 每段 30.5 分鐘，各自捨去成 30 後加總
        addPause(id, "2026-11-30T09:10", "2026-11-30T09:40:30");
        addPause(id, "2026-11-30T10:00", "2026-11-30T10:30:30");

        // 耗時 301 分鐘 − 停表 60 = 241 分鐘：若以精確停表 61 分鐘計算則剛好 240，此處應判逾期
        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T14:01");

        Ticket ticket = reload(id);
        assertThat(ticket.getPausedMinutes()).isEqualTo(60L);
        assertThat(ticket.getResolutionBreached()).isTrue();
    }

    // ---- 進出 Pending 的停表歷程 ----

    @ParameterizedTest(name = "原因={0}")
    @NullSource
    @ValueSource(strings = "等待使用者回覆")
    void enterPending_writesOpenPauseAndKeepsPausedMinutes(String reason) {
        Long id = openTicket(Priority.P2, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");
        setPausedMinutes(id, 17L);

        // 帶奈秒的時鐘：停表紀錄與歷程使用同一個截到微秒的時間
        transitionAt(id, TicketStatus.PENDING, "2026-11-30T10:00:00.123456789", reason);

        assertThat(pauses(id)).singleElement().satisfies(pause -> {
            assertThat(pause.getEnteredAt()).isEqualTo(at("2026-11-30T10:00:00.123456"));
            assertThat(pause.getEnteredAt()).isEqualTo(lastTransition(id).getChangedAt());
            assertThat(pause.getExitedAt()).isNull();
            assertThat(pause.getReason()).isEqualTo(reason);
        });
        // 仍在 Pending 的這段尚未計入
        assertThat(reload(id).getPausedMinutes()).isEqualTo(17L);
    }

    /** architecture.md 8.1 的例子：週五 17:00 進入、下週一 10:00 離開，累加 120 分鐘。 */
    @Test
    void leavePendingToAssigned_endsPauseAndAddsWorkingMinutes() {
        Long id = openTicket(Priority.P3, at("2026-11-27T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-27T09:05");
        transitionAt(id, TicketStatus.PENDING, "2026-11-27T17:00", "等待採購");
        assertThat(reload(id).getPausedMinutes()).isZero();

        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T10:00", "已到貨");

        assertThat(reload(id).getPausedMinutes()).isEqualTo(120L);
        assertThat(pauses(id)).singleElement().satisfies(pause -> {
            assertThat(pause.getEnteredAt()).isEqualTo(at("2026-11-27T17:00"));
            assertThat(pause.getExitedAt()).isEqualTo(at("2026-11-30T10:00"));
            assertThat(pause.getExitedAt()).isEqualTo(lastTransition(id).getChangedAt());
            // 保留進入 Pending 時的原因
            assertThat(pause.getReason()).isEqualTo("等待採購");
        });
        assertThat(lastTransition(id).getReason()).isEqualTo("已到貨");
    }

    /** 離開到 Assigned 是在原值上累加這一段，不是整張重算。 */
    @Test
    void leavePendingToAssigned_addsOntoStoredValue() {
        Long id = openTicket(Priority.P2, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");
        transitionAt(id, TicketStatus.PENDING, "2026-11-30T10:00");
        setPausedMinutes(id, 50L);

        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T10:30");

        assertThat(reload(id).getPausedMinutes()).isEqualTo(80L);
    }

    /** 多次進出各一筆紀錄，每段各自捨去成整數分鐘後累加；重開不清空，再次解決時的重算結果一致。 */
    @Test
    void multiplePauses_accumulateAndSurviveReopen() {
        Long id = openTicket(Priority.P1, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");

        transitionAt(id, TicketStatus.PENDING, "2026-11-30T09:10");
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:40:30");
        assertThat(reload(id).getPausedMinutes()).isEqualTo(30L);

        transitionAt(id, TicketStatus.PENDING, "2026-11-30T10:00");
        assertThat(reload(id).getPausedMinutes()).isEqualTo(30L);
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T10:30:30");
        // 各段 30.5 分鐘各自捨去：60，不是 61
        assertThat(reload(id).getPausedMinutes()).isEqualTo(60L);

        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T12:00");
        assertThat(reload(id).getPausedMinutes()).isEqualTo(60L);

        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T12:30");
        assertThat(reload(id).getPausedMinutes()).isEqualTo(60L);
        assertThat(pauses(id)).hasSize(2);

        transitionAt(id, TicketStatus.PENDING, "2026-11-30T13:00");
        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T14:00");

        Ticket ticket = reload(id);
        assertThat(ticket.getPausedMinutes()).isEqualTo(120L);
        // 耗時 300 − 停表 120 = 180
        assertThat(ticket.getResolutionBreached()).isFalse();
        assertThat(pauses(id)).extracting(PauseHistory::getEnteredAt, PauseHistory::getExitedAt)
                .containsExactly(
                        tuple(at("2026-11-30T09:10"), at("2026-11-30T09:40:30")),
                        tuple(at("2026-11-30T10:00"), at("2026-11-30T10:30:30")),
                        tuple(at("2026-11-30T13:00"), at("2026-11-30T14:00")));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({"PENDING, CLOSED", "PENDING, PENDING", "OPEN, PENDING", "CLOSED, PENDING"})
    void illegalTransition_writesNoPauseRecord(TicketStatus from, TicketStatus to) {
        Long id = openTicket(Priority.P2, at("2026-11-30T09:00"));
        setStatus(id, from);
        if (from == TicketStatus.PENDING) {
            addPause(id, "2026-11-30T10:00", null);
        }
        List<String> before = pauseSnapshot(id);

        assertThatThrownBy(() -> transitionAt(id, to, "2026-11-30T11:00"))
                .isInstanceOf(BusinessException.class);

        assertThat(pauseSnapshot(id)).isEqualTo(before);
        assertThat(reload(id).getStatus()).isEqualTo(from);
        assertThat(transitions(id)).isEmpty();
    }

    // ---- 停表資料錯誤 ----

    /** PENDING 卻沒有未結束的停表紀錄（只有已結束的舊紀錄）：拒絕離開，不補建資料。 */
    @ParameterizedTest(name = "PENDING -> {0}")
    @CsvSource({"ASSIGNED", "RESOLVED"})
    void leavePendingWithoutOpenPause_isRejected(TicketStatus to) {
        Long id = openTicket(Priority.P2, at("2026-11-30T09:00"));
        setStatus(id, TicketStatus.PENDING);
        addPause(id, "2026-11-30T09:10", "2026-11-30T09:40");

        assertDataErrorLeavesEverythingUnchanged(id, to);
    }

    /** 不在 PENDING 卻已有未結束的停表紀錄：拒絕進入 PENDING 或 RESOLVED。 */
    @ParameterizedTest(name = "ASSIGNED -> {0}")
    @CsvSource({"PENDING", "RESOLVED"})
    void enterPendingOrResolvedWithDanglingPause_isRejected(TicketStatus to) {
        Long id = openTicket(Priority.P2, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");
        addPause(id, "2026-11-30T10:00", null);

        assertDataErrorLeavesEverythingUnchanged(id, to);
    }

    /** 多筆未結束紀錄無法判斷該結束哪一筆，同樣拒絕（由單筆查詢丟出例外）。 */
    @ParameterizedTest(name = "PENDING -> {0}")
    @CsvSource({"ASSIGNED", "RESOLVED"})
    void leavePendingWithMultipleOpenPauses_isRejected(TicketStatus to) {
        Long id = openTicket(Priority.P2, at("2026-11-30T09:00"));
        setStatus(id, TicketStatus.PENDING);
        addPause(id, "2026-11-30T10:00", null);
        addPause(id, "2026-11-30T11:00", null);
        List<String> before = pauseSnapshot(id);

        assertThatThrownBy(() -> transitionAt(id, to, "2026-11-30T14:00"))
                .isInstanceOf(IncorrectResultSizeDataAccessException.class);

        assertThat(reload(id).getStatus()).isEqualTo(TicketStatus.PENDING);
        assertThat(pauseSnapshot(id)).isEqualTo(before);
        assertThat(transitions(id)).isEmpty();
    }

    // ---- 停表寫入的交易回滾 ----

    /** 轉移歷程寫入失敗時，停表紀錄的新增或結束、paused_minutes 與解決欄位都一併回復。 */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({"ASSIGNED, PENDING", "PENDING, ASSIGNED", "PENDING, RESOLVED"})
    void historyWriteFailure_rollsBackPauseChanges(TicketStatus from, TicketStatus to) {
        Long id = openTicket(Priority.P2, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");
        if (from == TicketStatus.PENDING) {
            transitionAt(id, TicketStatus.PENDING, "2026-11-30T10:00");
        }
        setPausedMinutes(id, 7L);
        List<String> pausesBefore = pauseSnapshot(id);
        int transitionCount = transitions(id).size();
        clock.set(at("2026-11-30T11:00"));

        // changed_by 超過欄位長度，讓歷程寫入失敗
        assertThatThrownBy(() -> service.transitionWithoutPermissionCheck(id, to, null, "x".repeat(256)))
                .isInstanceOf(DataIntegrityViolationException.class);

        Ticket ticket = reload(id);
        assertThat(ticket.getStatus()).isEqualTo(from);
        assertThat(ticket.getPausedMinutes()).isEqualTo(7L);
        assertThat(ticket.getResolvedAt()).isNull();
        assertThat(ticket.getResolutionBreached()).isNull();
        assertThat(pauseSnapshot(id)).isEqualTo(pausesBefore);
        assertThat(transitions(id)).hasSize(transitionCount);
    }

    // ---- 轉派、重開 ----

    @Test
    void respondedFieldsAreWrittenOnceAndSurviveReassignAndReopen() {
        Long id = openTicket(Priority.P1, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:20");
        LocalDateTime respondedAt = at("2026-11-30T09:20");
        assertResponse(id, respondedAt, true);

        transitionAt(id, TicketStatus.PENDING, "2026-11-30T09:30");
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:40");
        assertResponse(id, respondedAt, true);

        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T10:00");
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T10:30");
        assertResponse(id, respondedAt, true);

        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T11:00");
        transitionAt(id, TicketStatus.CLOSED, "2026-11-30T12:00");
        assertResponse(id, respondedAt, true);
    }

    @Test
    void reopen_clearsResolutionResultAndKeepsDueTimes() {
        LocalDateTime responseDueAt = at("2026-11-30T09:15");
        LocalDateTime resolutionDueAt = at("2026-11-30T13:00");
        Long id = openTicket(Priority.P1, at("2026-11-30T09:00"));
        setDueTimes(id, responseDueAt, resolutionDueAt);
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:10");
        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T12:00");
        assertThat(reload(id).getResolutionBreached()).isFalse();

        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T12:30");

        Ticket ticket = reload(id);
        assertThat(ticket.getResolvedAt()).isNull();
        assertThat(ticket.getResolutionBreached()).isNull();
        assertThat(ticket.getResponseDueAt()).isEqualTo(responseDueAt);
        assertThat(ticket.getResolutionDueAt()).isEqualTo(resolutionDueAt);
        assertThat(ticket.getRespondedAt()).isEqualTo(at("2026-11-30T09:10"));
        assertThat(ticket.getResponseBreached()).isFalse();
    }

    /** 停在 Resolved 的時間照算：從 created_at 算到最後一次 resolved_at。 */
    @Test
    void resolvingAgain_rejudgesIncludingTimeSpentInResolved() {
        Long id = openTicket(Priority.P1, at("2026-11-30T09:00"));
        setDueTimes(id, at("2026-11-30T09:15"), at("2026-11-30T13:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:10");
        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T12:00");
        assertThat(reload(id).getResolutionBreached()).isFalse();

        // 在 Resolved 停了 3 小時才重開，30 分鐘後再次解決：耗時 390 > 240
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T15:00");
        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T15:30");

        Ticket ticket = reload(id);
        assertThat(ticket.getResolvedAt()).isEqualTo(at("2026-11-30T15:30"));
        assertThat(ticket.getResolutionBreached()).isTrue();
        assertThat(ticket.getResolutionDueAt()).isEqualTo(at("2026-11-30T13:00"));
    }

    @Test
    void resolvingAgain_canStillMeetTheLimit() {
        Long id = openTicket(Priority.P2, at("2026-11-30T09:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:10");
        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T10:00");
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T17:00");

        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T18:00");

        Ticket ticket = reload(id);
        assertThat(ticket.getResolvedAt()).isEqualTo(at("2026-11-30T18:00"));
        assertThat(ticket.getResolutionBreached()).isFalse();
    }

    /** 逾期以當下日曆重算，不比對建單時寫入的 due time。 */
    @Test
    void judgementIgnoresStoredDueTimes() {
        Long id = openTicket(Priority.P2, at("2026-12-01T17:00"));
        // 刻意寫入一個已過期的 due time（如同以未登錄週三休假的舊日曆算出）
        setDueTimes(id, at("2026-12-01T18:00"), at("2026-12-02T17:00"));
        transitionAt(id, TicketStatus.ASSIGNED, "2026-12-01T17:30");

        transitionAt(id, TicketStatus.RESOLVED, "2026-12-03T17:00");

        assertThat(reload(id).getResolutionBreached()).isFalse();
        assertThat(reload(id).getResolutionDueAt()).isEqualTo(at("2026-12-02T17:00"));
    }

    // ---- 輔助方法 ----

    private Long openTicket(Priority priority, LocalDateTime createdAt) {
        Ticket ticket = new Ticket();
        ticket.setTitle("SLA 測試工單");
        ticket.setPriority(priority);
        ticket.setRequesterId("requester-under-test");
        ticket.setStatus(TicketStatus.OPEN);
        ticket.setCreatedAt(createdAt);
        Long id = ticketRepository.save(ticket).getId();
        assertThat(reload(id).getCreatedAt()).isEqualTo(createdAt);
        return id;
    }

    private void transitionAt(Long id, TicketStatus to, String at) {
        transitionAt(id, to, at, null);
    }

    private void transitionAt(Long id, TicketStatus to, String at, String reason) {
        clock.set(at(at));
        service.transitionWithoutPermissionCheck(id, to, reason, "engineer_a");
    }

    /** 直接改資料庫狀態，用來製造停表紀錄與狀態不一致的資料。 */
    private void setStatus(Long id, TicketStatus status) {
        Ticket ticket = reload(id);
        ticket.setStatus(status);
        ticketRepository.save(ticket);
    }

    private List<PauseHistory> pauses(Long ticketId) {
        return pauseHistoryRepository.findByTicketIdOrderByEnteredAtAsc(ticketId);
    }

    /** PauseHistory 沒有值相等性，轉成字串以比較整批紀錄是否有任何變動。 */
    private List<String> pauseSnapshot(Long ticketId) {
        return pauses(ticketId).stream()
                .map(p -> p.getId() + "|" + p.getEnteredAt() + "|" + p.getExitedAt() + "|" + p.getReason())
                .toList();
    }

    private List<StatusTransition> transitions(Long ticketId) {
        return statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(ticketId);
    }

    private StatusTransition lastTransition(Long ticketId) {
        List<StatusTransition> all = transitions(ticketId);
        return all.get(all.size() - 1);
    }

    private void assertDataErrorLeavesEverythingUnchanged(Long id, TicketStatus to) {
        setPausedMinutes(id, 7L);
        Ticket before = reload(id);
        List<String> pausesBefore = pauseSnapshot(id);
        int transitionCount = transitions(id).size();

        assertThatThrownBy(() -> transitionAt(id, to, "2026-11-30T14:00"))
                .isInstanceOf(IllegalStateException.class);

        Ticket after = reload(id);
        assertThat(after.getStatus()).isEqualTo(before.getStatus());
        assertThat(after.getPausedMinutes()).isEqualTo(7L);
        assertThat(after.getResolvedAt()).isNull();
        assertThat(after.getResolutionBreached()).isNull();
        assertThat(after.getVersion()).isEqualTo(before.getVersion());
        assertThat(pauseSnapshot(id)).isEqualTo(pausesBefore);
        assertThat(transitions(id)).hasSize(transitionCount);
    }

    private void addPause(Long ticketId, String enteredAt, String exitedAt) {
        PauseHistory pause = new PauseHistory();
        pause.setTicket(ticketRepository.getReferenceById(ticketId));
        pause.setEnteredAt(at(enteredAt));
        pause.setExitedAt(exitedAt == null ? null : at(exitedAt));
        pause.setReason("測試停表");
        pauseHistoryRepository.save(pause);
    }

    private void setPausedMinutes(Long id, long minutes) {
        Ticket ticket = reload(id);
        ticket.setPausedMinutes(minutes);
        ticketRepository.save(ticket);
    }

    private void setDueTimes(Long id, LocalDateTime responseDueAt, LocalDateTime resolutionDueAt) {
        Ticket ticket = reload(id);
        ticket.setResponseDueAt(responseDueAt);
        ticket.setResolutionDueAt(resolutionDueAt);
        ticketRepository.save(ticket);
    }

    private void assertResponse(Long id, LocalDateTime respondedAt, boolean breached) {
        Ticket ticket = reload(id);
        assertThat(ticket.getRespondedAt()).isEqualTo(respondedAt);
        assertThat(ticket.getResponseBreached()).isEqualTo(breached);
    }

    private Ticket reload(Long id) {
        return ticketRepository.findById(id).orElseThrow();
    }

    private static LocalDateTime at(String text) {
        return LocalDateTime.parse(text);
    }
}

package com.smartticket.ticket.sla;

import com.smartticket.ticket.entity.PauseHistory;
import com.smartticket.ticket.entity.Priority;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SLA 時限換算、到期時間與逾期判定（architecture.md 3.1、3.3、8.1）。
 * 範例日曆（測試自訂）：休假日 2026-12-02（週三）、補班日 2026-12-05（週六）。
 */
class SlaCalculatorTest {

    private final SlaCalculator plain = new SlaCalculator(new WorkCalendar(List.of(), List.of()));

    private final SlaCalculator sample = new SlaCalculator(
            new WorkCalendar(List.of(LocalDate.of(2026, 12, 2)), List.of(LocalDate.of(2026, 12, 5))));

    @Test
    void policies_matchArchitectureTable() {
        assertThat(SlaPolicy.of(Priority.P1))
                .isEqualTo(new SlaPolicy(Duration.ofMinutes(15), false, Duration.ofMinutes(240)));
        assertThat(SlaPolicy.of(Priority.P2))
                .isEqualTo(new SlaPolicy(Duration.ofMinutes(60), false, Duration.ofMinutes(540)));
        assertThat(SlaPolicy.of(Priority.P3))
                .isEqualTo(new SlaPolicy(Duration.ofMinutes(540), true, Duration.ofMinutes(2700)));
    }

    // ---- 預估到期時間 ----

    @ParameterizedTest(name = "{0} 建單 {1}")
    @CsvSource({
            // P1、P2 回應按日曆時間，週末與下班照算；解決按工作時間
            "P1, 2026-11-30T10:00, 2026-11-30T10:15, 2026-11-30T14:00",
            "P1, 2026-11-28T23:50, 2026-11-29T00:05, 2026-11-30T13:00",
            "P2, 2026-11-30T17:30, 2026-11-30T18:30, 2026-12-01T17:30",
            // architecture.md 6.1：週五 17:59 的 P2 解決到期為下週一 17:59
            "P2, 2026-11-27T17:59, 2026-11-27T18:59, 2026-11-30T17:59",
            // P3 回應與解決皆按工作時間；建單在工作時段外時從下一個時段起算
            "P3, 2026-11-30T09:00, 2026-11-30T18:00, 2026-12-04T18:00",
            "P3, 2026-11-27T20:00, 2026-11-30T18:00, 2026-12-04T18:00",
            "P3, 2026-11-27T17:00, 2026-11-30T17:00, 2026-12-04T17:00"})
    void dueTimes_plainCalendar(Priority priority, String createdAt, String responseDue, String resolutionDue) {
        SlaDueTimes due = plain.dueTimes(priority, at(createdAt));

        assertThat(due.responseDueAt()).isEqualTo(at(responseDue));
        assertThat(due.resolutionDueAt()).isEqualTo(at(resolutionDue));
    }

    @Test
    void dueTimes_followHolidayAndMakeupWorkday() {
        // 週一 09:00 的 P3：週三休假、週六補班，第 5 個工作天落在週六
        SlaDueTimes due = sample.dueTimes(Priority.P3, at("2026-11-30T09:00"));

        assertThat(due.responseDueAt()).isEqualTo(at("2026-11-30T18:00"));
        assertThat(due.resolutionDueAt()).isEqualTo(at("2026-12-05T18:00"));
    }

    @Test
    void dueTimes_p1ResponseIgnoresHoliday() {
        SlaDueTimes due = sample.dueTimes(Priority.P1, at("2026-12-02T10:00"));

        assertThat(due.responseDueAt()).isEqualTo(at("2026-12-02T10:15"));
        assertThat(due.resolutionDueAt()).isEqualTo(at("2026-12-03T13:00"));
    }

    // ---- 回應逾期 ----

    @ParameterizedTest(name = "{0} {1} -> {2} 逾期={3}")
    @CsvSource({
            "P1, 2026-11-30T10:00, 2026-11-30T10:15, false",
            "P1, 2026-11-30T10:00, 2026-11-30T10:15:00.000001, true",
            // 日曆時間：週末照算
            "P1, 2026-11-28T10:00, 2026-11-28T10:16, true",
            "P2, 2026-11-27T17:30, 2026-11-27T18:30, false",
            "P2, 2026-11-27T17:30, 2026-11-27T18:30:00.000001, true",
            // P3 工作時間：週五 17:00 到週一 17:00 = 60 + 480 = 540
            "P3, 2026-11-27T17:00, 2026-11-30T17:00, false",
            "P3, 2026-11-27T17:00, 2026-11-30T17:00:00.000001, true"})
    void responseBreached(Priority priority, String createdAt, String respondedAt, boolean expected) {
        assertThat(plain.isResponseBreached(priority, at(createdAt), at(respondedAt))).isEqualTo(expected);
    }

    // ---- 解決逾期 ----

    @ParameterizedTest(name = "{0} {1} -> {2} 停表 {3} 逾期={4}")
    @CsvSource({
            "P1, 2026-11-30T09:00, 2026-11-30T13:00, 0, false",
            "P1, 2026-11-30T09:00, 2026-11-30T13:00:00.000001, 0, true",
            "P2, 2026-11-27T17:59, 2026-11-30T17:59, 0, false",
            "P2, 2026-11-27T17:59, 2026-11-30T17:59:00.000001, 0, true",
            "P3, 2026-11-30T09:00, 2026-12-04T18:00, 0, false",
            "P3, 2026-11-30T09:00, 2026-12-07T09:00:00.000001, 0, true",
            // 扣除停表：耗時 300 − 停表 60 = 240，剛好達成
            "P1, 2026-11-30T09:00, 2026-11-30T14:00, 60, false",
            "P1, 2026-11-30T09:00, 2026-11-30T14:00:00.000001, 60, true"})
    void resolutionBreached(Priority priority, String createdAt, String resolvedAt, long pausedMinutes,
                            boolean expected) {
        assertThat(plain.isResolutionBreached(priority, at(createdAt), at(resolvedAt), pausedMinutes))
                .isEqualTo(expected);
    }

    // ---- 停表分鐘 ----

    @Test
    void pausedWorkingMinutes_countsOnlyEndedRecords() {
        List<PauseHistory> pauses = List.of(
                pause("2026-11-27T17:00", "2026-11-30T10:00"),
                pause("2026-11-30T14:00", null));

        assertThat(plain.pausedWorkingMinutes(pauses)).isEqualTo(120);
    }

    @Test
    void pausedWorkingMinutes_floorsEachRecordBeforeSumming() {
        // 兩段各 30.5 分鐘：各自捨去為 30 後加總 = 60（不是 61）
        List<PauseHistory> pauses = List.of(
                pause("2026-11-30T10:00", "2026-11-30T10:30:30"),
                pause("2026-11-30T11:00", "2026-11-30T11:30:30"),
                pause("2026-11-30T12:00", "2026-11-30T12:00:59.999999"));

        assertThat(plain.pausedWorkingMinutes(pauses)).isEqualTo(60);
    }

    @Test
    void pausedWorkingMinutes_usesCurrentCalendar() {
        List<PauseHistory> pauses = List.of(pause("2026-12-01T17:00", "2026-12-03T10:00"));

        assertThat(plain.pausedWorkingMinutes(pauses)).isEqualTo(660);
        assertThat(sample.pausedWorkingMinutes(pauses)).isEqualTo(120);
    }

    @Test
    void pausedWorkingMinutes_emptyIsZero() {
        assertThat(plain.pausedWorkingMinutes(List.of())).isZero();
    }

    private static PauseHistory pause(String enteredAt, String exitedAt) {
        PauseHistory pause = new PauseHistory();
        pause.setEnteredAt(at(enteredAt));
        pause.setExitedAt(exitedAt == null ? null : at(exitedAt));
        return pause;
    }

    private static LocalDateTime at(String text) {
        return LocalDateTime.parse(text);
    }
}

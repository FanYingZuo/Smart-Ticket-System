package com.smartticket.ticket.sla;

import com.smartticket.ticket.entity.PauseHistory;
import com.smartticket.ticket.entity.Priority;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 臨時停班的扣除（architecture.md 3.3）。2026-11-27 週五、11-28/29 週末、11-30 週一、12-05 週六。
 * 範例年度行事曆（測試自訂）：休假日 2026-12-02（週三）、補班日 2026-12-05（週六）。
 * 停班時段以 {@code 起點/終點} 表示，多筆以分號分隔。
 */
class WorkCalendarClosureTest {

    private final WorkCalendar plain = new WorkCalendar(List.of(), List.of());

    private final WorkCalendar sample = new WorkCalendar(
            List.of(LocalDate.of(2026, 12, 2)), List.of(LocalDate.of(2026, 12, 5)));

    @ParameterizedTest(name = "停班 {0}：週一工作 {1} 分鐘")
    @CsvSource({
            // 部分時段
            "2026-11-30T13:00/2026-11-30T15:00, 420",
            // 13:00 起停班
            "2026-11-30T13:00/2026-12-01T00:00, 240",
            // 全天，以整日或以工作時段表示
            "2026-11-30T00:00/2026-12-01T00:00, 0",
            "2026-11-30T09:00/2026-11-30T18:00, 0",
            // 部分落在工作時段外，只扣重疊的部分
            "2026-11-30T07:00/2026-11-30T10:00, 480",
            "2026-11-30T17:00/2026-11-30T22:00, 480",
            // 完全在工作時段外，或剛好相接
            "2026-11-30T18:00/2026-11-30T23:00, 540",
            "2026-11-30T05:00/2026-11-30T09:00, 540",
            // 只在週末
            "2026-11-28T00:00/2026-11-30T00:00, 540",
            // 重疊取聯集：部分重疊、包含、完全相同、相接、不相交、輸入未排序
            "2026-11-30T10:00/2026-11-30T12:00;2026-11-30T11:00/2026-11-30T13:00, 360",
            "2026-11-30T10:00/2026-11-30T15:00;2026-11-30T11:00/2026-11-30T12:00, 240",
            "2026-11-30T10:00/2026-11-30T12:00;2026-11-30T10:00/2026-11-30T12:00, 420",
            "2026-11-30T10:00/2026-11-30T11:00;2026-11-30T11:00/2026-11-30T12:00, 420",
            "2026-11-30T14:00/2026-11-30T15:00;2026-11-30T10:00/2026-11-30T11:00, 420",
            "2026-11-30T11:00/2026-11-30T13:00;2026-11-30T10:00/2026-11-30T12:00;2026-11-30T12:30/2026-11-30T14:00, 300",
            // 前一週開始、延續到當天，之後另有一段
            "2026-11-27T12:00/2026-11-30T10:00;2026-11-30T17:00/2026-11-30T18:00, 420"})
    void closuresAreDeductedAsUnion(String closures, long expectedMinutes) {
        assertThat(with(plain, closures).workingTimeBetween(at("2026-11-30T00:00"), at("2026-12-01T00:00")))
                .isEqualTo(Duration.ofMinutes(expectedMinutes));
    }

    @ParameterizedTest(name = "{1} -> {2}，停班 {0}：{3}")
    @CsvSource({
            // 跨日：週一扣 120、週二扣 540、週三扣 120，剩 840 分鐘
            "2026-11-30T16:00/2026-12-02T11:00, 2026-11-30T09:00, 2026-12-02T18:00, PT14H",
            // 跨週末：週末不重複扣除，週五扣 360、週一扣 180
            "2026-11-27T12:00/2026-11-30T12:00, 2026-11-27T09:00, 2026-11-30T18:00, PT9H",
            // 查詢區間的端點落在停班中
            "2026-11-30T10:00/2026-11-30T14:00, 2026-11-30T11:00, 2026-11-30T15:00, PT1H",
            "2026-11-30T10:00/2026-11-30T14:00, 2026-11-30T11:00, 2026-11-30T13:00, PT0S",
            // 秒以下的精度
            "2026-11-30T10:00/2026-11-30T10:00:00.000001, 2026-11-30T09:00, 2026-11-30T11:00, PT1H59M59.999999S"})
    void closuresAcrossDays(String closures, String start, String end, Duration expected) {
        assertThat(with(plain, closures).workingTimeBetween(at(start), at(end))).isEqualTo(expected);
    }

    @Test
    void closureOnHoliday_isNotDeductedTwice() {
        WorkCalendar closed = with(sample, "2026-12-01T17:00/2026-12-03T10:00");

        // 週二 09:00 到週四 18:00 原為 1080（週三休假）；停班只再扣週二 60 與週四 60
        assertThat(closed.workingTimeBetween(at("2026-12-01T09:00"), at("2026-12-03T18:00")))
                .isEqualTo(Duration.ofMinutes(960));
    }

    @Test
    void closureOnMakeupWorkday_isDeducted() {
        WorkCalendar closed = with(sample, "2026-12-05T13:00/2026-12-05T18:00");

        assertThat(closed.workingTimeBetween(at("2026-12-05T00:00"), at("2026-12-06T00:00")))
                .isEqualTo(Duration.ofMinutes(240));
    }

    /** 取消後以不含該筆的清單重建日曆：時段恢復為工作時間；原日曆物件不受影響。 */
    @Test
    void withClosures_doesNotAccumulateOrModifyOriginal() {
        LocalDateTime start = at("2026-11-30T09:00");
        LocalDateTime end = at("2026-11-30T18:00");
        WorkCalendar closed = with(plain, "2026-11-30T09:00/2026-11-30T18:00");

        assertThat(closed.workingTimeBetween(start, end)).isZero();
        assertThat(closed.withClosures(List.of()).workingTimeBetween(start, end))
                .isEqualTo(Duration.ofMinutes(540));
        assertThat(plain.workingTimeBetween(start, end)).isEqualTo(Duration.ofMinutes(540));
    }

    @ParameterizedTest(name = "停班 {0}：{1} + {2} 分鐘 = {3}")
    @CsvSource({
            // 停班把一天切成兩段
            "2026-11-30T10:00/2026-11-30T12:00, 2026-11-30T09:00, 240, 2026-11-30T15:00",
            // 剛好用完停班前的時段：停在停班開始，多 1 分鐘才跨到停班後
            "2026-11-30T10:00/2026-11-30T12:00, 2026-11-30T09:00, 60, 2026-11-30T10:00",
            "2026-11-30T10:00/2026-11-30T12:00, 2026-11-30T09:00, 61, 2026-11-30T12:01",
            // 起點在停班中或剛好在停班開始
            "2026-11-30T10:00/2026-11-30T12:00, 2026-11-30T11:00, 30, 2026-11-30T12:30",
            "2026-11-30T10:00/2026-11-30T12:00, 2026-11-30T10:00, 30, 2026-11-30T12:30",
            // 隔天全天停班
            "2026-12-01T00:00/2026-12-02T00:00, 2026-11-30T17:00, 120, 2026-12-02T10:00",
            // 很早開始、跨多天的停班
            "2026-11-20T00:00/2026-12-02T12:00, 2026-11-30T09:00, 60, 2026-12-02T13:00",
            // 下午停班且延續到下週一中午
            "2026-11-27T13:00/2026-11-30T12:00, 2026-11-27T12:00, 120, 2026-11-30T13:00"})
    void addWorkingTime_skipsClosures(String closures, String start, long minutes, String expected) {
        WorkCalendar closed = with(plain, closures);

        LocalDateTime due = closed.addWorkingTime(at(start), Duration.ofMinutes(minutes));

        assertThat(due).isEqualTo(at(expected));
        assertThat(closed.workingTimeBetween(at(start), due)).isEqualTo(Duration.ofMinutes(minutes));
    }

    /** 3.3：P1、P2 回應按日曆時間，不受停班影響；P3 回應與所有解決時限受影響。 */
    @Test
    void slaCalculator_closureAffectsOnlyWorkingTimeLimits() {
        SlaCalculator calculator = new SlaCalculator(with(plain, "2026-11-30T00:00/2026-12-01T00:00"));
        LocalDateTime created = at("2026-11-30T09:00");

        assertThat(calculator.isResponseBreached(Priority.P1, created, at("2026-11-30T09:16"))).isTrue();
        assertThat(calculator.isResponseBreached(Priority.P2, created, at("2026-11-30T10:01"))).isTrue();
        // 週一全天停班：到週二 18:00 剛好 540 工作分鐘
        assertThat(calculator.isResponseBreached(Priority.P3, created, at("2026-12-01T18:00"))).isFalse();
        assertThat(calculator.isResolutionBreached(Priority.P1, created, at("2026-12-01T13:00"), 0)).isFalse();
        assertThat(calculator.isResolutionBreached(
                Priority.P1, created, at("2026-12-01T13:00:00.000001"), 0)).isTrue();

        assertThat(calculator.dueTimes(Priority.P1, created))
                .isEqualTo(new SlaDueTimes(at("2026-11-30T09:15"), at("2026-12-01T13:00")));
        assertThat(calculator.dueTimes(Priority.P2, created))
                .isEqualTo(new SlaDueTimes(at("2026-11-30T10:00"), at("2026-12-01T18:00")));
        assertThat(calculator.dueTimes(Priority.P3, created))
                .isEqualTo(new SlaDueTimes(at("2026-12-01T18:00"), at("2026-12-07T18:00")));
    }

    @Test
    void slaCalculator_pausedMinutesExcludeClosures() {
        SlaCalculator calculator = new SlaCalculator(with(plain, "2026-11-30T11:00/2026-11-30T12:00"));
        PauseHistory pause = new PauseHistory();
        pause.setEnteredAt(at("2026-11-30T10:00"));
        pause.setExitedAt(at("2026-11-30T13:00"));

        assertThat(calculator.pausedWorkingMinutes(List.of(pause))).isEqualTo(120);
    }

    @ParameterizedTest
    @CsvSource({
            "2026-11-30T10:00, 2026-11-30T10:00",
            "2026-11-30T10:00, 2026-11-30T09:00"})
    void timeRange_requiresEndAfterStart(String start, String end) {
        assertThatThrownBy(() -> new TimeRange(at(start), at(end)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static WorkCalendar with(WorkCalendar calendar, String closures) {
        return calendar.withClosures(Arrays.stream(closures.split(";"))
                .map(text -> text.split("/"))
                .map(parts -> new TimeRange(at(parts[0]), at(parts[1])))
                .toList());
    }

    private static LocalDateTime at(String text) {
        return LocalDateTime.parse(text);
    }
}

package com.smartticket.ticket.sla;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 工作日曆的邊界（architecture.md 3.3、6.1、8.1）。
 * 2026-11-27 為週五、11-28/29 為週末、11-30 為週一；12-05 為週六。
 * 範例日曆的日期為測試自訂，不代表實際行事曆：休假日 2026-12-02（週三）、補班日 2026-12-05（週六）。
 */
class WorkCalendarTest {

    private static final LocalDate SAMPLE_HOLIDAY = LocalDate.of(2026, 12, 2);
    private static final LocalDate SAMPLE_MAKEUP = LocalDate.of(2026, 12, 5);

    /** 只有週一至五的基本日曆。 */
    private final WorkCalendar plain = new WorkCalendar(List.of(), List.of());

    /** 含範例休假日與補班日的日曆。 */
    private final WorkCalendar sample = new WorkCalendar(List.of(SAMPLE_HOLIDAY), List.of(SAMPLE_MAKEUP));

    // ---- architecture.md 的兩個例子 ----

    @Test
    void example_p2CreatedFriday1759_isDueMonday1759() {
        LocalDateTime due = plain.addWorkingTime(at("2026-11-27T17:59"), Duration.ofMinutes(540));

        assertThat(due).isEqualTo(at("2026-11-30T17:59"));
    }

    @Test
    void example_pauseFriday1700ToMonday1000_is120Minutes() {
        Duration paused = plain.workingTimeBetween(at("2026-11-27T17:00"), at("2026-11-30T10:00"));

        assertThat(paused).isEqualTo(Duration.ofMinutes(120));
    }

    // ---- 工作時間累計 ----

    @ParameterizedTest(name = "{0} -> {1} = {2} 分鐘")
    @CsvSource({
            // 起點在工作時段前
            "2026-11-30T07:00, 2026-11-30T10:00, 60",
            // 起訖都在工作時段中
            "2026-11-30T10:15, 2026-11-30T11:45, 90",
            // 起點在工作時段後，隔天才開始計算
            "2026-11-30T19:00, 2026-12-01T10:00, 60",
            // 起訖都在同一天下班後
            "2026-11-30T18:30, 2026-11-30T23:00, 0",
            // 終點在工作時段前
            "2026-11-30T05:00, 2026-11-30T08:59, 0",
            // 起點在週末
            "2026-11-28T10:00, 2026-11-30T09:30, 30",
            // 起訖都在週末
            "2026-11-28T10:00, 2026-11-29T15:00, 0",
            // 跨多天：週一 09:00 到週五 18:00 剛好 5 個工作天
            "2026-11-30T09:00, 2026-12-04T18:00, 2700",
            // 跨週末的多天
            "2026-11-26T12:00, 2026-12-01T12:00, 1620",
            // 剛好 09:00 到 18:00
            "2026-11-30T09:00, 2026-11-30T18:00, 540",
            // 從 18:00 到隔天 09:00
            "2026-11-30T18:00, 2026-12-01T09:00, 0",
            // 18:00 跨到隔天 09:01
            "2026-11-30T18:00, 2026-12-01T09:01, 1",
            // 08:59 到 09:01
            "2026-11-30T08:59, 2026-11-30T09:01, 1",
            // 17:59 到 18:01
            "2026-11-30T17:59, 2026-11-30T18:01, 1"})
    void workingTimeBetween_plainCalendar(String start, String end, long expectedMinutes) {
        assertThat(plain.workingTimeBetween(at(start), at(end))).isEqualTo(Duration.ofMinutes(expectedMinutes));
    }

    @Test
    void workingTimeBetween_startEqualOrAfterEnd_isZero() {
        assertThat(plain.workingTimeBetween(at("2026-11-30T10:00"), at("2026-11-30T10:00"))).isZero();
        assertThat(plain.workingTimeBetween(at("2026-11-30T11:00"), at("2026-11-30T10:00"))).isZero();
        assertThat(plain.workingTimeBetween(at("2026-12-04T11:00"), at("2026-11-30T10:00"))).isZero();
    }

    @Test
    void workingTimeBetween_keepsSubMinutePrecision() {
        LocalDateTime start = at("2026-11-30T09:00");

        assertThat(plain.workingTimeBetween(start, start.plusSeconds(30).plusNanos(500_000_000)))
                .isEqualTo(Duration.ofMillis(30_500));
        assertThat(plain.workingTimeBetween(at("2026-11-30T17:59:59.999999"), at("2026-12-01T09:00:00.000001")))
                .isEqualTo(Duration.ofNanos(2_000));
    }

    @Test
    void workingTimeBetween_skipsHoliday() {
        // 週二 17:00 到週四 10:00：週三休假日整天不計
        LocalDateTime start = at("2026-12-01T17:00");
        LocalDateTime end = at("2026-12-03T10:00");

        assertThat(sample.workingTimeBetween(start, end)).isEqualTo(Duration.ofMinutes(120));
        assertThat(plain.workingTimeBetween(start, end)).isEqualTo(Duration.ofMinutes(660));
    }

    @Test
    void workingTimeBetween_insideHoliday_isZero() {
        assertThat(sample.workingTimeBetween(at("2026-12-02T09:00"), at("2026-12-02T18:00"))).isZero();
    }

    @Test
    void workingTimeBetween_countsMakeupWorkday() {
        // 週五 17:00 到週一 10:00：週六補班日按 09:00–18:00 計算
        LocalDateTime start = at("2026-12-04T17:00");
        LocalDateTime end = at("2026-12-07T10:00");

        assertThat(sample.workingTimeBetween(start, end)).isEqualTo(Duration.ofMinutes(660));
        assertThat(plain.workingTimeBetween(start, end)).isEqualTo(Duration.ofMinutes(120));
    }

    @Test
    void workingTimeBetween_makeupWorkdayUsesWorkingHoursOnly() {
        assertThat(sample.workingTimeBetween(at("2026-12-05T07:00"), at("2026-12-05T20:00")))
                .isEqualTo(Duration.ofMinutes(540));
        assertThat(sample.workingTimeBetween(at("2026-12-05T18:00"), at("2026-12-06T23:00"))).isZero();
    }

    @Test
    void isWorkday() {
        assertThat(plain.isWorkday(LocalDate.of(2026, 11, 27))).isTrue();
        assertThat(plain.isWorkday(LocalDate.of(2026, 11, 28))).isFalse();
        assertThat(plain.isWorkday(LocalDate.of(2026, 11, 29))).isFalse();
        assertThat(sample.isWorkday(SAMPLE_HOLIDAY)).isFalse();
        assertThat(sample.isWorkday(SAMPLE_MAKEUP)).isTrue();
        assertThat(sample.isWorkday(SAMPLE_MAKEUP.plusDays(1))).isFalse();
    }

    // ---- 累加工作時間（到期時間） ----

    @ParameterizedTest(name = "{0} + {1} 分鐘 = {2}")
    @CsvSource({
            // 起點在工作時段前：從當天 09:00 起算
            "2026-11-30T07:00, 60, 2026-11-30T10:00",
            // 起點在工作時段中
            "2026-11-30T10:30, 60, 2026-11-30T11:30",
            // 起點在工作時段後：從隔天 09:00 起算
            "2026-11-30T19:00, 60, 2026-12-01T10:00",
            // 起點在週末：從週一 09:00 起算
            "2026-11-28T10:00, 15, 2026-11-30T09:15",
            // 剛好 09:00
            "2026-11-30T09:00, 1, 2026-11-30T09:01",
            // 剛好 18:00：當天已無工作時間
            "2026-11-30T18:00, 1, 2026-12-01T09:01",
            // 剛好用完當天時段：停在 18:00，不跳到隔天 09:00
            "2026-11-30T09:00, 540, 2026-11-30T18:00",
            "2026-11-30T17:00, 60, 2026-11-30T18:00",
            // 跨多天
            "2026-11-30T09:00, 2700, 2026-12-04T18:00",
            "2026-11-30T09:00, 2701, 2026-12-07T09:01",
            // P1 解決時限跨夜
            "2026-11-30T16:00, 240, 2026-12-01T11:00"})
    void addWorkingTime_plainCalendar(String start, long minutes, String expected) {
        assertThat(plain.addWorkingTime(at(start), Duration.ofMinutes(minutes))).isEqualTo(at(expected));
    }

    @Test
    void addWorkingTime_skipsHoliday() {
        assertThat(sample.addWorkingTime(at("2026-12-01T17:00"), Duration.ofMinutes(120)))
                .isEqualTo(at("2026-12-03T10:00"));
        // 起點落在休假日
        assertThat(sample.addWorkingTime(at("2026-12-02T10:00"), Duration.ofMinutes(30)))
                .isEqualTo(at("2026-12-03T09:30"));
    }

    @Test
    void addWorkingTime_countsMakeupWorkday() {
        assertThat(sample.addWorkingTime(at("2026-12-04T17:00"), Duration.ofMinutes(120)))
                .isEqualTo(at("2026-12-05T10:00"));
        assertThat(plain.addWorkingTime(at("2026-12-04T17:00"), Duration.ofMinutes(120)))
                .isEqualTo(at("2026-12-07T10:00"));
    }

    @Test
    void addWorkingTime_zero_returnsStart() {
        LocalDateTime start = at("2026-11-28T10:00");

        assertThat(plain.addWorkingTime(start, Duration.ZERO)).isEqualTo(start);
    }

    @Test
    void addWorkingTime_negative_isRejected() {
        assertThatThrownBy(() -> plain.addWorkingTime(at("2026-11-30T10:00"), Duration.ofMinutes(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({
            "2026-11-27T17:59, 540",
            "2026-11-28T03:00, 2700",
            "2026-12-01T17:00, 240",
            "2026-12-04T12:34:56.789, 1000"})
    void addWorkingTime_isInverseOfWorkingTimeBetween(String start, long minutes) {
        Duration amount = Duration.ofMinutes(minutes);
        LocalDateTime due = sample.addWorkingTime(at(start), amount);

        assertThat(sample.workingTimeBetween(at(start), due)).isEqualTo(amount);
    }

    // ---- 設定矛盾 ----

    @Test
    void sameDateInBothLists_isRejected() {
        assertThatThrownBy(() -> new WorkCalendar(List.of(SAMPLE_MAKEUP), List.of(SAMPLE_MAKEUP)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2026-12-05");
    }

    @Test
    void makeupWorkdayOnWeekday_isRejected() {
        assertThatThrownBy(() -> new WorkCalendar(List.of(), List.of(LocalDate.of(2026, 12, 4))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2026-12-04");
    }

    @Test
    void holidayOnWeekend_isAllowed() {
        WorkCalendar calendar = new WorkCalendar(List.of(LocalDate.of(2026, 11, 28)), List.of());

        assertThat(calendar.isWorkday(LocalDate.of(2026, 11, 28))).isFalse();
    }

    private static LocalDateTime at(String text) {
        return LocalDateTime.parse(text);
    }
}

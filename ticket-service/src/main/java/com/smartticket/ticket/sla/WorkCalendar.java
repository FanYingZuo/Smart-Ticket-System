package com.smartticket.ticket.sla;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 工作日曆（architecture.md 3.3），以 java.time 自行實作。
 * <ul>
 *   <li>工作時段：週一至五 09:00–18:00，每日 9 小時連續計算，不扣午休。</li>
 *   <li>休假日整天不計；補班日（週末）按 09:00–18:00 計算。</li>
 * </ul>
 * 所有時間皆視為 Asia/Taipei 當地時間（{@link com.smartticket.ticket.config.BusinessTimeZone}），
 * 本類別不做時區換算。建立後不可變更，執行緒安全。
 */
public final class WorkCalendar {

    static final LocalTime WORK_START = LocalTime.of(9, 0);
    static final LocalTime WORK_END = LocalTime.of(18, 0);

    private final Set<LocalDate> holidays;
    private final Set<LocalDate> makeupWorkdays;

    /**
     * @throws IllegalArgumentException 同一天同時列在兩份清單，或補班日不是週末（設定矛盾，啟動時即失敗）
     */
    public WorkCalendar(Collection<LocalDate> holidays, Collection<LocalDate> makeupWorkdays) {
        this.holidays = Set.copyOf(holidays);
        this.makeupWorkdays = Set.copyOf(makeupWorkdays);

        Set<LocalDate> both = new HashSet<>(this.holidays);
        both.retainAll(this.makeupWorkdays);
        if (!both.isEmpty()) {
            throw new IllegalArgumentException("日期同時列在休假日與補班日：" + new TreeSet<>(both));
        }
        Set<LocalDate> weekdayMakeups = new TreeSet<>();
        for (LocalDate date : this.makeupWorkdays) {
            if (!isWeekend(date)) {
                weekdayMakeups.add(date);
            }
        }
        if (!weekdayMakeups.isEmpty()) {
            throw new IllegalArgumentException("補班日須落在週末：" + weekdayMakeups);
        }
    }

    public static WorkCalendar from(WorkCalendarProperties properties) {
        return new WorkCalendar(properties.holidays(), properties.makeupWorkdays());
    }

    /** 該日是否有 09:00–18:00 的工作時段。 */
    public boolean isWorkday(LocalDate date) {
        if (holidays.contains(date)) {
            return false;
        }
        return !isWeekend(date) || makeupWorkdays.contains(date);
    }

    /**
     * {@code start} 到 {@code end} 之間落在工作時段內的精確時間（不截成整數分鐘）。
     * 起點晚於或等於終點時回傳 0。
     */
    public Duration workingTimeBetween(LocalDateTime start, LocalDateTime end) {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (!start.isBefore(end)) {
            return Duration.ZERO;
        }
        Duration total = Duration.ZERO;
        for (LocalDate date = start.toLocalDate(); !date.isAfter(end.toLocalDate()); date = date.plusDays(1)) {
            if (!isWorkday(date)) {
                continue;
            }
            LocalDateTime from = max(start, date.atTime(WORK_START));
            LocalDateTime to = min(end, date.atTime(WORK_END));
            if (from.isBefore(to)) {
                total = total.plus(Duration.between(from, to));
            }
        }
        return total;
    }

    /**
     * 從 {@code start} 起累加 {@code workingTime} 的工作時間，回傳到期時間。
     * 起點落在工作時段外時，從下一個工作時段開始起算；剛好用完一個時段時停在該日 18:00。
     * 累加 0 時直接回傳起點。
     */
    public LocalDateTime addWorkingTime(LocalDateTime start, Duration workingTime) {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(workingTime, "workingTime");
        if (workingTime.isNegative()) {
            throw new IllegalArgumentException("workingTime 不可為負：" + workingTime);
        }
        if (workingTime.isZero()) {
            return start;
        }
        Duration remaining = workingTime;
        LocalDateTime cursor = start;
        while (true) {
            LocalDate date = cursor.toLocalDate();
            LocalDateTime dayEnd = date.atTime(WORK_END);
            if (isWorkday(date) && cursor.isBefore(dayEnd)) {
                LocalDateTime segmentStart = max(cursor, date.atTime(WORK_START));
                Duration available = Duration.between(segmentStart, dayEnd);
                if (remaining.compareTo(available) <= 0) {
                    return segmentStart.plus(remaining);
                }
                remaining = remaining.minus(available);
            }
            cursor = date.plusDays(1).atStartOfDay();
        }
    }

    private static boolean isWeekend(LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        return day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY;
    }

    private static LocalDateTime max(LocalDateTime a, LocalDateTime b) {
        return a.isAfter(b) ? a : b;
    }

    private static LocalDateTime min(LocalDateTime a, LocalDateTime b) {
        return a.isBefore(b) ? a : b;
    }
}

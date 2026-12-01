package com.smartticket.ticket.sla;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 工作日曆（architecture.md 3.3），以 java.time 自行實作。
 * <ul>
 *   <li>工作時段：週一至五 09:00–18:00，每日 9 小時連續計算，不扣午休。</li>
 *   <li>休假日整天不計；補班日（週末）按 09:00–18:00 計算。</li>
 *   <li>臨時停班時段從上述工作時段中扣除；多筆重疊時取聯集（見 {@link #withClosures}）。</li>
 * </ul>
 * 所有時間皆視為 Asia/Taipei 當地時間（{@link com.smartticket.ticket.config.BusinessTimeZone}），
 * 本類別不做時區換算，也不讀資料庫：臨時停班由呼叫端傳入。建立後不可變更，執行緒安全。
 */
public final class WorkCalendar {

    static final LocalTime WORK_START = LocalTime.of(9, 0);
    static final LocalTime WORK_END = LocalTime.of(18, 0);

    private final Set<LocalDate> holidays;
    private final Set<LocalDate> makeupWorkdays;
    /** 臨時停班的聯集：key 為開始、value 為結束，各段互不重疊也不相接。 */
    private final NavigableMap<LocalDateTime, LocalDateTime> closures;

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
        this.closures = Collections.emptyNavigableMap();
    }

    private WorkCalendar(WorkCalendar annual, NavigableMap<LocalDateTime, LocalDateTime> closures) {
        this.holidays = annual.holidays;
        this.makeupWorkdays = annual.makeupWorkdays;
        this.closures = closures;
    }

    public static WorkCalendar from(WorkCalendarProperties properties) {
        return new WorkCalendar(properties.holidays(), properties.makeupWorkdays());
    }

    /**
     * 回傳套用指定臨時停班時段的新日曆，本物件不變。年度行事曆沿用，停班時段以本次傳入的為準（不累加）。
     * 時段彼此重疊時取聯集；停班與非工作時段重疊的部分本來就不計工作時間，不會重複扣除。
     *
     * @param ranges 未取消的臨時停班時段
     */
    public WorkCalendar withClosures(Collection<TimeRange> ranges) {
        List<TimeRange> sorted = new ArrayList<>(ranges);
        sorted.sort(Comparator.comparing(TimeRange::start));
        NavigableMap<LocalDateTime, LocalDateTime> merged = new TreeMap<>();
        for (TimeRange range : sorted) {
            Map.Entry<LocalDateTime, LocalDateTime> last = merged.lastEntry();
            if (last == null || range.start().isAfter(last.getValue())) {
                merged.put(range.start(), range.end());
            } else if (range.end().isAfter(last.getValue())) {
                merged.put(last.getKey(), range.end());
            }
        }
        return new WorkCalendar(this, Collections.unmodifiableNavigableMap(merged));
    }

    /** 依年度行事曆判斷該日是否有 09:00–18:00 的工作時段；不考慮臨時停班。 */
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
            for (TimeRange segment : workingSegments(date)) {
                LocalDateTime from = max(start, segment.start());
                LocalDateTime to = min(end, segment.end());
                if (from.isBefore(to)) {
                    total = total.plus(Duration.between(from, to));
                }
            }
        }
        return total;
    }

    /**
     * 從 {@code start} 起累加 {@code workingTime} 的工作時間，回傳到期時間。
     * 起點落在工作時段外時，從下一個工作時段開始起算；剛好用完一個時段時停在該時段結束處
     * （該日 18:00，或臨時停班開始的時間）。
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
        for (LocalDate date = start.toLocalDate(); ; date = date.plusDays(1)) {
            for (TimeRange segment : workingSegments(date)) {
                if (!start.isBefore(segment.end())) {
                    continue;
                }
                LocalDateTime segmentStart = max(start, segment.start());
                Duration available = Duration.between(segmentStart, segment.end());
                if (remaining.compareTo(available) <= 0) {
                    return segmentStart.plus(remaining);
                }
                remaining = remaining.minus(available);
            }
        }
    }

    /** 該日實際的工作時段（依時間先後）：年度行事曆的 09:00–18:00 扣除臨時停班。 */
    private List<TimeRange> workingSegments(LocalDate date) {
        if (!isWorkday(date)) {
            return List.of();
        }
        LocalDateTime cursor = date.atTime(WORK_START);
        LocalDateTime dayEnd = date.atTime(WORK_END);
        List<TimeRange> segments = new ArrayList<>();
        // 從開始時間不晚於當日上班時間的最後一段停班看起，它可能延續到當天
        LocalDateTime firstKey = closures.floorKey(cursor);
        NavigableMap<LocalDateTime, LocalDateTime> candidates =
                firstKey == null ? closures : closures.tailMap(firstKey, true);
        for (Map.Entry<LocalDateTime, LocalDateTime> closure : candidates.entrySet()) {
            if (!closure.getKey().isBefore(dayEnd)) {
                break;
            }
            if (closure.getKey().isAfter(cursor)) {
                segments.add(new TimeRange(cursor, closure.getKey()));
            }
            cursor = max(cursor, closure.getValue());
        }
        if (cursor.isBefore(dayEnd)) {
            segments.add(new TimeRange(cursor, dayEnd));
        }
        return segments;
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

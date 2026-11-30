package com.smartticket.ticket.sla;

import com.smartticket.ticket.entity.PauseHistory;
import com.smartticket.ticket.entity.Priority;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Objects;

/**
 * SLA 的到期時間與逾期判定（architecture.md 3.1、3.3、8.1）。
 * 判定一律在事件發生時以「當下的日曆」重算，不比對 due time；耗時以精確時間比較，
 * 剛好等於時限算達成，超過才算逾期。
 */
public class SlaCalculator {

    private final WorkCalendar calendar;

    public SlaCalculator(WorkCalendar calendar) {
        this.calendar = Objects.requireNonNull(calendar, "calendar");
    }

    /**
     * 建單時呼叫：依優先級與建單時間算出預估到期時間。
     * P1、P2 回應按日曆時間；P3 回應與所有解決時限按工作時間，建單在工作時段外時從下一個工作時段起算。
     */
    public SlaDueTimes dueTimes(Priority priority, LocalDateTime createdAt) {
        Objects.requireNonNull(createdAt, "createdAt");
        SlaPolicy policy = SlaPolicy.of(priority);
        LocalDateTime responseDueAt = policy.responseUsesWorkingTime()
                ? calendar.addWorkingTime(createdAt, policy.responseLimit())
                : createdAt.plus(policy.responseLimit());
        LocalDateTime resolutionDueAt = calendar.addWorkingTime(createdAt, policy.resolutionWorkingLimit());
        return new SlaDueTimes(responseDueAt, resolutionDueAt);
    }

    /**
     * 回應是否逾期：P1、P2 比較 createdAt 到 respondedAt 的日曆時間；P3 比較兩者之間的工作時間。
     */
    public boolean isResponseBreached(Priority priority, LocalDateTime createdAt, LocalDateTime respondedAt) {
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(respondedAt, "respondedAt");
        SlaPolicy policy = SlaPolicy.of(priority);
        Duration elapsed = policy.responseUsesWorkingTime()
                ? calendar.workingTimeBetween(createdAt, respondedAt)
                : Duration.between(createdAt, respondedAt);
        return elapsed.compareTo(policy.responseLimit()) > 0;
    }

    /**
     * 解決是否逾期：createdAt 到 resolvedAt 的工作時間，扣除 pausedMinutes 後超過解決時限。
     */
    public boolean isResolutionBreached(Priority priority, LocalDateTime createdAt, LocalDateTime resolvedAt,
                                        long pausedMinutes) {
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(resolvedAt, "resolvedAt");
        SlaPolicy policy = SlaPolicy.of(priority);
        Duration elapsed = calendar.workingTimeBetween(createdAt, resolvedAt)
                .minus(Duration.ofMinutes(pausedMinutes));
        return elapsed.compareTo(policy.resolutionWorkingLimit()) > 0;
    }

    /**
     * 以當下日曆重算停表分鐘：只計入已結束（exitedAt 非 NULL）的紀錄；
     * 每段的工作時間先無條件捨去成整數分鐘再加總。
     */
    public long pausedWorkingMinutes(Collection<PauseHistory> pauseHistories) {
        long total = 0;
        for (PauseHistory pause : pauseHistories) {
            if (pause.getExitedAt() == null) {
                continue;
            }
            total += calendar.workingTimeBetween(pause.getEnteredAt(), pause.getExitedAt()).toMinutes();
        }
        return total;
    }
}

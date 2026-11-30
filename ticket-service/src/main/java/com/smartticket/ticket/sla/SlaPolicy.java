package com.smartticket.ticket.sla;

import com.smartticket.ticket.entity.Priority;

import java.time.Duration;
import java.util.Objects;

/**
 * 各優先級的 SLA 時限（architecture.md 3.1）。
 *
 * @param responseLimit             回應時限
 * @param responseUsesWorkingTime   回應時限是否按工作時間累加（P3）；否則按日曆時間（P1、P2）
 * @param resolutionWorkingLimit    解決時限，一律按工作時間累加
 */
public record SlaPolicy(Duration responseLimit, boolean responseUsesWorkingTime, Duration resolutionWorkingLimit) {

    /** 1 個工作天 = 9 工作小時 = 540 工作分鐘。 */
    static final Duration ONE_WORKING_DAY = Duration.ofMinutes(540);

    // switch expression 必須涵蓋所有 enum 值，新增優先級卻漏了時限時會編譯失敗
    public static SlaPolicy of(Priority priority) {
        Objects.requireNonNull(priority, "priority");
        return switch (priority) {
            case P1 -> new SlaPolicy(Duration.ofMinutes(15), false, Duration.ofHours(4));
            case P2 -> new SlaPolicy(Duration.ofHours(1), false, ONE_WORKING_DAY);
            case P3 -> new SlaPolicy(ONE_WORKING_DAY, true, ONE_WORKING_DAY.multipliedBy(5));
        };
    }
}

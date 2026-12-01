package com.smartticket.ticket.dto;

import com.smartticket.ticket.entity.WorkClosure;

import java.time.LocalDateTime;

/** 臨時停班回應；cancelledBy、cancelledAt 為 null 表示有效。 */
public record WorkClosureResponse(
        Long id,
        LocalDateTime startsAt,
        LocalDateTime endsAt,
        String reason,
        String createdBy,
        LocalDateTime createdAt,
        String cancelledBy,
        LocalDateTime cancelledAt) {

    public static WorkClosureResponse from(WorkClosure closure) {
        return new WorkClosureResponse(
                closure.getId(),
                closure.getStartsAt(),
                closure.getEndsAt(),
                closure.getReason(),
                closure.getCreatedBy(),
                closure.getCreatedAt(),
                closure.getCancelledBy(),
                closure.getCancelledAt());
    }
}

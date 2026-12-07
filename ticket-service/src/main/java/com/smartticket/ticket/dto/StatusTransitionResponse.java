package com.smartticket.ticket.dto;

import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.TicketStatus;

import java.time.LocalDateTime;

/** 狀態轉移歷程的一筆（architecture.md 9.1）。 */
public record StatusTransitionResponse(
        Long id,
        TicketStatus fromStatus,
        TicketStatus toStatus,
        String changedBy,
        LocalDateTime changedAt,
        String reason) {

    public static StatusTransitionResponse from(StatusTransition transition) {
        return new StatusTransitionResponse(
                transition.getId(),
                transition.getFromStatus(),
                transition.getToStatus(),
                transition.getChangedBy(),
                transition.getChangedAt(),
                transition.getReason());
    }
}

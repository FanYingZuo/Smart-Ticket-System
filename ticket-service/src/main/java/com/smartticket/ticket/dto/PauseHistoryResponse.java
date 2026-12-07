package com.smartticket.ticket.dto;

import com.smartticket.ticket.entity.PauseHistory;

import java.time.LocalDateTime;

/** 停表歷程的一筆（architecture.md 9.1）。仍在 Pending 時 exitedAt 為 null。 */
public record PauseHistoryResponse(Long id, LocalDateTime enteredAt, LocalDateTime exitedAt, String reason) {

    public static PauseHistoryResponse from(PauseHistory pause) {
        return new PauseHistoryResponse(
                pause.getId(), pause.getEnteredAt(), pause.getExitedAt(), pause.getReason());
    }
}

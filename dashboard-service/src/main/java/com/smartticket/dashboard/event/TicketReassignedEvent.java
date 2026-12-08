package com.smartticket.dashboard.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.LocalDateTime;

/**
 * 工單轉派事件（routing key ticket.reassigned，architecture.md 9.6）。
 * 忽略未知欄位。
 *
 * @param eventId   事件唯一識別（UUID）
 * @param changedAt Asia/Taipei 當地時間
 * @param requestId 轉派請求的 ID，可能為 null
 * @param ticket    提交後的工單快照
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TicketReassignedEvent(
        String eventId,
        Long ticketId,
        String fromTeam,
        String toTeam,
        String changedBy,
        LocalDateTime changedAt,
        String requestId,
        TicketSnapshot ticket) implements TicketEvent {
}

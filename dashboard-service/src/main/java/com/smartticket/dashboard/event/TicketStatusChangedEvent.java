package com.smartticket.dashboard.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.LocalDateTime;

/**
 * 工單狀態轉移事件（routing key ticket.status.changed，architecture.md 9.6）。
 * 忽略未知欄位；狀態以字串接收，不依賴 ticket-service 的列舉。
 *
 * @param eventId   事件唯一識別（UUID）
 * @param changedAt Asia/Taipei 當地時間
 * @param requestId 觸發轉移的請求 ID，可能為 null
 * @param ticket    提交後的工單快照
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TicketStatusChangedEvent(
        String eventId,
        Long ticketId,
        String fromStatus,
        String toStatus,
        String changedBy,
        LocalDateTime changedAt,
        String requestId,
        TicketSnapshot ticket) implements TicketEvent {
}

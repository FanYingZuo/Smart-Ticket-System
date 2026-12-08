package com.smartticket.ticket.event;

import java.time.LocalDateTime;

/**
 * 工單轉派事件，轉派交易提交後發布到 RabbitMQ（routing key {@link TicketEventTopology#REASSIGNED_ROUTING_KEY}，
 * architecture.md 9.6，2026-12-07 新增）。轉派不改變狀態，因此不發布狀態轉移事件。
 * 不含 Token 或其他敏感資料。
 *
 * @param eventId   事件唯一識別（UUID）
 * @param fromTeam  轉派前的組別；原本沒有組別時為 null
 * @param toTeam    轉派後的組別
 * @param changedAt Asia/Taipei 當地時間，與歷程表的 changed_at 相同
 * @param requestId 轉派請求的 ID（4.2）；沒有請求時為 null
 * @param ticket    提交後的工單快照；version 為提交後的值（6.5）
 */
public record TicketReassignedEvent(
        String eventId,
        Long ticketId,
        String fromTeam,
        String toTeam,
        String changedBy,
        LocalDateTime changedAt,
        String requestId,
        TicketSnapshot ticket) {
}

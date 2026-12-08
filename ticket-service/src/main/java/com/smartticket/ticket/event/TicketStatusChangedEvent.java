package com.smartticket.ticket.event;

import com.smartticket.ticket.entity.TicketStatus;

import java.time.LocalDateTime;

/**
 * 工單狀態轉移事件，交易提交後發布到 RabbitMQ（architecture.md 4、6.4、9.6）。
 * 不含 Token 或其他敏感資料。
 *
 * @param eventId   事件唯一識別（UUID），消費端以此做冪等
 * @param changedAt Asia/Taipei 當地時間，與歷程表的 changed_at 相同
 * @param requestId 觸發轉移的請求 ID（4.2）；沒有請求（系統動作）時為 null
 * @param ticket    提交後的工單快照（9.6，2026-12-07 新增）；version 為提交後的值（6.5）
 */
public record TicketStatusChangedEvent(
        String eventId,
        Long ticketId,
        TicketStatus fromStatus,
        TicketStatus toStatus,
        String changedBy,
        LocalDateTime changedAt,
        String requestId,
        TicketSnapshot ticket) {
}

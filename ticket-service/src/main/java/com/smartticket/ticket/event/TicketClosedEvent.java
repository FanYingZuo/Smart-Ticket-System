package com.smartticket.ticket.event;

import com.smartticket.ticket.entity.Priority;

import java.time.LocalDateTime;

/**
 * 「工單已結案」事件，工單轉為 CLOSED 的交易提交後發布到 RabbitMQ（routing key {@link TicketEventTopology#CLOSED_ROUTING_KEY}，
 * architecture.md 5.1、9.6，2026-12-07 新增）。由 kb-service 寫入相似歷史工單的檢索副本。不含 Token 或其他敏感資料。
 * <p>
 * 事件含工單的 title、description 與 resolution：log 只能記 eventId 與 ticketId（architecture.md 4.2）。
 * {@link #toString()} 因此刻意不輸出這些欄位。
 *
 * @param eventId     事件唯一識別（UUID），同時設為 AMQP messageId
 * @param resolution  解法摘要：該工單最後一次轉為 RESOLVED 時的轉移原因；可為 null
 * @param closedAt    結案時間（Asia/Taipei 當地時間），與歷程表的 changed_at 相同
 * @param requestId   結案請求的 ID（4.2）；沒有請求時為 null
 */
public record TicketClosedEvent(
        String eventId,
        Long ticketId,
        String title,
        String description,
        String category,
        Priority priority,
        String resolution,
        LocalDateTime closedAt,
        String requestId) {

    @Override
    public String toString() {
        return "TicketClosedEvent[eventId=" + eventId + ", ticketId=" + ticketId + "]";
    }
}

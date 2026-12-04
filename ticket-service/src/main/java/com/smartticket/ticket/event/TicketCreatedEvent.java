package com.smartticket.ticket.event;

import com.smartticket.ticket.entity.Priority;

/**
 * 「工單已建立」事件，建單交易提交後發布到 RabbitMQ（routing key {@link TicketEventTopology#CREATED_ROUTING_KEY}），
 * 由 ai-assist-service 消費後呼叫 Jev 判斷標記與分數（architecture.md 5.2）。不含 Token 或其他敏感資料。
 * <p>
 * 事件含工單的 title 與 description：log 只能記 eventId 與 ticketId（5.2 日誌）。
 * {@link #toString()} 因此刻意不輸出這兩個欄位，避免整個事件物件被誤寫進 log。
 *
 * @param eventId   事件唯一識別（UUID），同時設為 AMQP messageId
 * @param requestId 建單請求的 ID（4.2）；沒有請求時為 null
 */
public record TicketCreatedEvent(
        String eventId,
        Long ticketId,
        String title,
        String description,
        Priority priority,
        String category,
        String requestId) {

    @Override
    public String toString() {
        return "TicketCreatedEvent[eventId=" + eventId + ", ticketId=" + ticketId + "]";
    }
}

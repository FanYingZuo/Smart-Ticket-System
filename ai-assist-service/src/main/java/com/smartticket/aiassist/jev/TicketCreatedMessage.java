package com.smartticket.aiassist.jev;

/**
 * 已通過型別檢查的「工單已建立」事件（architecture.md 5.2）。
 * 含工單的 title 與 description：{@link #toString()} 刻意只輸出 eventId 與 ticketId，避免整個物件被寫進 log。
 *
 * @param eventId   事件唯一識別（UUID）
 * @param requestId 建單請求的 id，格式不合法或沒有時為 null
 */
public record TicketCreatedMessage(
        String eventId,
        long ticketId,
        String title,
        String description,
        String priority,
        String category,
        String requestId) {

    @Override
    public String toString() {
        return "TicketCreatedMessage[eventId=" + eventId + ", ticketId=" + ticketId + "]";
    }
}

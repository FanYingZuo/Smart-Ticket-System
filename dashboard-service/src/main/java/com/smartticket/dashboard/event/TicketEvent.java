package com.smartticket.dashboard.event;

/**
 * 本服務消費的工單事件共同介面（architecture.md 9.6）。
 * 兩種事件都帶提交後的工單快照；本服務只用快照與工單 ID 更新讀取模型。
 */
public interface TicketEvent {

    String eventId();

    Long ticketId();

    String requestId();

    TicketSnapshot ticket();
}

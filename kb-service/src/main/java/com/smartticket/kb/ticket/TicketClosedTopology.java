package com.smartticket.kb.ticket;

/**
 * 「工單已結案」消費端的佇列拓樸（architecture.md 5.1、9.6，2026-12-07 定案）。
 * 本服務是消費端，自行宣告主佇列、綁定與死信佇列；topic exchange 與死信 exchange 以同參數宣告（冪等）。
 */
public final class TicketClosedTopology {

    /** 既有的 topic exchange（durable），發布端為 ticket-service */
    public static final String EXCHANGE = "ticket.events";
    public static final String ROUTING_KEY = "ticket.closed";
    /** 本服務的主佇列（architecture.md 9.6：佇列名稱 消費服務.事件） */
    public static final String QUEUE = "kb.ticket-closed";

    /** 死信 exchange（direct），與其他消費端共用 */
    public static final String DEAD_LETTER_EXCHANGE = "ticket.events.dlx";
    public static final String DEAD_LETTER_ROUTING_KEY = "kb.ticket-closed.dead";
    public static final String DEAD_LETTER_QUEUE = "kb.ticket-closed.dlq";

    /** 監聽器 id */
    public static final String LISTENER_ID = "ticketClosedListener";
    /** 本佇列專用的容器工廠：重試與死信設定只套用在這個佇列 */
    public static final String CONTAINER_FACTORY = "ticketClosedListenerContainerFactory";

    /** 訊息 header：request id（architecture.md 4.2） */
    public static final String REQUEST_ID_HEADER = "X-Request-Id";

    private TicketClosedTopology() {
    }
}

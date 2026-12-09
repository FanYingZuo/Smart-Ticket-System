package com.smartticket.aiassist.jev;

/**
 * 「工單已建立」消費端的佇列拓樸（architecture.md 5.2、9.6，2026-12-04 定案，沿用 notification-service 的命名）。
 * 本服務是消費端，自行宣告主佇列、綁定與死信佇列；topic exchange 與死信 exchange 以同參數宣告（冪等）。
 * 「Jev 判斷結果」也發布到同一個 topic exchange。
 */
public final class TicketCreatedTopology {

    /** 既有的 topic exchange（durable），發布端為 ticket-service，本服務也發布結果 */
    public static final String EXCHANGE = "ticket.events";
    public static final String ROUTING_KEY = "ticket.created";
    /** 本服務的主佇列 */
    public static final String QUEUE = "ai-assist.ticket-created";

    /** 死信 exchange（direct），與其他消費端共用 */
    public static final String DEAD_LETTER_EXCHANGE = "ticket.events.dlx";
    public static final String DEAD_LETTER_ROUTING_KEY = "ai-assist.ticket-created.dead";
    public static final String DEAD_LETTER_QUEUE = "ai-assist.ticket-created.dlq";

    /** 監聽器 id */
    public static final String LISTENER_ID = "ticketCreatedListener";
    /** 本佇列專用的容器工廠：重試與死信設定只套用在這個佇列 */
    public static final String CONTAINER_FACTORY = "ticketCreatedListenerContainerFactory";

    /** 訊息 header：request id（architecture.md 4.2） */
    public static final String REQUEST_ID_HEADER = "X-Request-Id";

    private TicketCreatedTopology() {
    }
}

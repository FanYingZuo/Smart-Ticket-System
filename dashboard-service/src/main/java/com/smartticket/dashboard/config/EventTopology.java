package com.smartticket.dashboard.config;

/**
 * 事件拓樸的名稱（architecture.md 9.6）。exchange 與 routing key 須與 ticket-service 的 TicketEventTopology 一致。
 * 本服務的佇列為 {@code dashboard.ticket-events}，同時綁定狀態變更與轉派兩個 routing key，不消費 ticket.created。
 */
public final class EventTopology {

    /** ticket-service 發布事件的 topic exchange（既有） */
    public static final String EXCHANGE = "ticket.events";
    public static final String STATUS_CHANGED_ROUTING_KEY = "ticket.status.changed";
    public static final String REASSIGNED_ROUTING_KEY = "ticket.reassigned";

    /** 本服務的主佇列（<消費服務>.<事件>） */
    public static final String QUEUE = "dashboard.ticket-events";

    /** 死信 exchange（direct，既有）：消費失敗的訊息由此進入死信佇列 */
    public static final String DEAD_LETTER_EXCHANGE = "ticket.events.dlx";
    public static final String DEAD_LETTER_ROUTING_KEY = "dashboard.ticket-events.dead";
    public static final String DEAD_LETTER_QUEUE = "dashboard.ticket-events.dlq";

    /** 訊息 header：request id（architecture.md 4.2） */
    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    /** 死信訊息 header：失敗原因（本系統自訂文字，不含例外原文） */
    public static final String FAILURE_REASON_HEADER = "x-failure-reason";
    /** 死信訊息 header：失敗的例外類型（只有類別名稱） */
    public static final String FAILURE_TYPE_HEADER = "x-failure-type";
    /** 死信訊息 header：進入死信佇列的時間（Asia/Taipei，ISO-8601） */
    public static final String FAILED_AT_HEADER = "x-failed-at";

    private EventTopology() {
    }
}

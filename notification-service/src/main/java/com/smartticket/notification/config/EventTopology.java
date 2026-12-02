package com.smartticket.notification.config;

/** 事件佇列拓樸的名稱。EXCHANGE 與 ROUTING_KEY 須與 ticket-service 的 TicketEventTopology 一致。 */
public final class EventTopology {

    /** ticket-service 發布事件的 topic exchange */
    public static final String EXCHANGE = "ticket.events";
    public static final String ROUTING_KEY = "ticket.status.changed";
    /** 本服務的主佇列 */
    public static final String QUEUE = "notification.ticket-status-changed";

    /** 死信 exchange（direct）：消費失敗的訊息由此進入死信佇列 */
    public static final String DEAD_LETTER_EXCHANGE = "ticket.events.dlx";
    public static final String DEAD_LETTER_ROUTING_KEY = "notification.ticket-status-changed.dead";
    public static final String DEAD_LETTER_QUEUE = "notification.ticket-status-changed.dlq";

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

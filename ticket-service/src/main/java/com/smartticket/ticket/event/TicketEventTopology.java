package com.smartticket.ticket.event;

/**
 * 事件的 exchange 與 routing key。須與 notification-service 的 EventTopology 一致。
 * 本服務只宣告 exchange；佇列、綁定與死信佇列由消費端 notification-service 宣告。
 */
public final class TicketEventTopology {

    /** topic exchange，durable */
    public static final String EXCHANGE = "ticket.events";
    public static final String STATUS_CHANGED_ROUTING_KEY = "ticket.status.changed";
    /** 訊息 header：request id（architecture.md 4.2） */
    public static final String REQUEST_ID_HEADER = "X-Request-Id";

    private TicketEventTopology() {
    }
}

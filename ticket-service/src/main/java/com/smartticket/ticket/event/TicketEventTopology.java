package com.smartticket.ticket.event;

/**
 * 事件的 exchange 與 routing key。須與 notification-service 的 EventTopology 一致。
 * <p>
 * 本服務發布事件時只宣告 exchange（{@link TicketEventConfig}）：狀態轉移事件的佇列、綁定與死信佇列由
 * notification-service 宣告，「工單已建立」事件的由 ai-assist-service 宣告（architecture.md 5.2）。
 * 本服務同時是「Jev 判斷結果」的消費端，該佇列由本服務宣告，名稱見 {@code com.smartticket.ticket.jev.JevResultTopology}。
 */
public final class TicketEventTopology {

    /** topic exchange，durable */
    public static final String EXCHANGE = "ticket.events";
    public static final String STATUS_CHANGED_ROUTING_KEY = "ticket.status.changed";
    /** 「工單已建立」事件（architecture.md 5.2） */
    public static final String CREATED_ROUTING_KEY = "ticket.created";
    /** 轉派事件（architecture.md 9.6，2026-12-07 新增） */
    public static final String REASSIGNED_ROUTING_KEY = "ticket.reassigned";
    /** 結案事件（architecture.md 9.6，2026-12-07 新增）：工單轉為 CLOSED 後發布，供 kb-service 寫入相似工單檢索 */
    public static final String CLOSED_ROUTING_KEY = "ticket.closed";
    /** 訊息 header：request id（architecture.md 4.2） */
    public static final String REQUEST_ID_HEADER = "X-Request-Id";

    private TicketEventTopology() {
    }
}

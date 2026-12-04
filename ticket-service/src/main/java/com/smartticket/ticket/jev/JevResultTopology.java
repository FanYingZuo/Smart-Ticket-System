package com.smartticket.ticket.jev;

import com.smartticket.ticket.event.TicketEventTopology;

/**
 * 「Jev 判斷結果」訊息的佇列拓樸（architecture.md 5.2，2026-12-04 定案）。
 * ai-assist-service 以 {@link #ROUTING_KEY} 發布到既有的 topic exchange；本服務是消費端，自行宣告主佇列、
 * 綁定、死信 exchange 與死信佇列（命名沿用 notification-service）。exchange 本身由發布端設定宣告。
 */
public final class JevResultTopology {

    /** 既有的 topic exchange（durable），與發布事件共用 */
    public static final String EXCHANGE = TicketEventTopology.EXCHANGE;
    public static final String ROUTING_KEY = "ticket.jev.result";
    /** 本服務的主佇列 */
    public static final String QUEUE = "ticket.jev-result";

    /** 死信 exchange（direct），與其他消費端共用：消費失敗的訊息由此進入死信佇列 */
    public static final String DEAD_LETTER_EXCHANGE = "ticket.events.dlx";
    public static final String DEAD_LETTER_ROUTING_KEY = "ticket.jev-result.dead";
    public static final String DEAD_LETTER_QUEUE = "ticket.jev-result.dlq";

    /** 監聽器 id，可由 RabbitListenerEndpointRegistry 取得對應的容器 */
    public static final String LISTENER_ID = "jevResultListener";
    /** 本佇列專用的容器工廠：重試與死信設定只套用在這個佇列 */
    public static final String CONTAINER_FACTORY = "jevResultListenerContainerFactory";

    private JevResultTopology() {
    }
}

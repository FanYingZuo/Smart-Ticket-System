package com.smartticket.ticket.jev;

import com.smartticket.ticket.event.TicketEventTopology;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 消費 {@link JevResultTopology#QUEUE}。只負責取出內容與 header 交給 {@link JevResultHandler}；
 * 重試與死信由容器的攔截器處理（見 {@link JevResultConsumerConfig}）。直接收原始 {@link Message}，
 * 解析失敗由 Handler 判定為毒訊息。
 * <p>
 * 與發布事件共用 {@code ticket.events.enabled} 開關：false 時（不需要 RabbitMQ 的測試）不建立監聽器。
 */
@Component
@ConditionalOnProperty(prefix = "ticket.events", name = "enabled", havingValue = "true", matchIfMissing = true)
public class JevResultListener {

    private final JevResultHandler handler;

    public JevResultListener(JevResultHandler handler) {
        this.handler = handler;
    }

    @RabbitListener(id = JevResultTopology.LISTENER_ID, queues = JevResultTopology.QUEUE,
            containerFactory = JevResultTopology.CONTAINER_FACTORY)
    public void onMessage(Message message) {
        Object requestId = message.getMessageProperties().getHeader(TicketEventTopology.REQUEST_ID_HEADER);
        handler.handle(message.getBody(), requestId instanceof String id ? id : null);
    }
}

package com.smartticket.notification.messaging;

import com.smartticket.notification.config.EventTopology;
import com.smartticket.notification.service.TicketEventHandler;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * 消費主佇列。只負責取出內容交給 {@link TicketEventHandler}；重試與死信由容器的攔截器處理
 * （見 {@link ConsumerConfig}）。直接收原始 {@link Message}，解析失敗由 Handler 判定為毒訊息。
 */
@Component
public class TicketEventListener {

    private final TicketEventHandler handler;

    public TicketEventListener(TicketEventHandler handler) {
        this.handler = handler;
    }

    @RabbitListener(queues = EventTopology.QUEUE)
    public void onMessage(Message message) {
        Object requestId = message.getMessageProperties().getHeader(EventTopology.REQUEST_ID_HEADER);
        handler.handle(message.getBody(), requestId instanceof String id ? id : null);
    }
}

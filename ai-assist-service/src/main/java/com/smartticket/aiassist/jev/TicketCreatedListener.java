package com.smartticket.aiassist.jev;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * 消費 {@link TicketCreatedTopology#QUEUE}。只取出內容與 header 交給 {@link TicketCreatedHandler}；
 * 重試與死信由容器的攔截器處理（見 {@link TicketCreatedConsumerConfig}）。
 */
@Component
public class TicketCreatedListener {

    private final TicketCreatedHandler handler;

    public TicketCreatedListener(TicketCreatedHandler handler) {
        this.handler = handler;
    }

    @RabbitListener(id = TicketCreatedTopology.LISTENER_ID, queues = TicketCreatedTopology.QUEUE,
            containerFactory = TicketCreatedTopology.CONTAINER_FACTORY)
    public void onMessage(Message message) {
        Object requestId = message.getMessageProperties().getHeader(TicketCreatedTopology.REQUEST_ID_HEADER);
        handler.handle(message.getBody(), requestId instanceof String id ? id : null);
    }
}

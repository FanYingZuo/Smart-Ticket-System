package com.smartticket.kb.ticket;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * 消費 {@link TicketClosedTopology#QUEUE}。只取出內容與 header 交給 {@link TicketClosedHandler}；
 * 重試與死信由容器的攔截器處理（見 {@link TicketClosedConsumerConfig}）。
 */
@Component
public class TicketClosedListener {

    private final TicketClosedHandler handler;

    public TicketClosedListener(TicketClosedHandler handler) {
        this.handler = handler;
    }

    @RabbitListener(id = TicketClosedTopology.LISTENER_ID, queues = TicketClosedTopology.QUEUE,
            containerFactory = TicketClosedTopology.CONTAINER_FACTORY)
    public void onMessage(Message message) {
        Object requestId = message.getMessageProperties().getHeader(TicketClosedTopology.REQUEST_ID_HEADER);
        handler.handle(message.getBody(), requestId instanceof String id ? id : null);
    }
}

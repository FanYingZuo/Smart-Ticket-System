package com.smartticket.dashboard.messaging;

import com.smartticket.dashboard.config.EventTopology;
import com.smartticket.dashboard.service.TicketEventHandler;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * 消費主佇列 {@code dashboard.ticket-events}（同時綁定狀態變更與轉派）。只負責取出內容交給 {@link TicketEventHandler}；
 * 重試與死信由容器的攔截器處理（見 {@link ConsumerConfig}）。
 * 事件類型由訊息的 routing key 判斷，不靠內容猜測。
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
        handler.handle(message.getMessageProperties().getReceivedRoutingKey(), message.getBody(),
                requestId instanceof String id ? id : null);
    }
}

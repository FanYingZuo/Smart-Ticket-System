package com.smartticket.ticket.event;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * 以 JSON 發布到 {@link TicketEventTopology#EXCHANGE}。本類別自行序列化，不使用帶 Java 型別 header 的轉換器，
 * 消費端因此不需要認得本服務的類別。訊息為持久化，並帶 {@code X-Request-Id} header（architecture.md 4.2）。
 */
@Component
@ConditionalOnProperty(prefix = "ticket.events", name = "enabled", havingValue = "true", matchIfMissing = true)
public class RabbitTicketEventPublisher implements TicketEventPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    public RabbitTicketEventPublisher(RabbitTemplate rabbitTemplate, ObjectMapper objectMapper) {
        this.rabbitTemplate = rabbitTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void publish(TicketStatusChangedEvent event) {
        byte[] body;
        try {
            body = objectMapper.writeValueAsBytes(event);
        } catch (JsonProcessingException ex) {
            // 不帶原始例外：訊息可能含事件內容
            throw new IllegalStateException("事件序列化失敗");
        }
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setMessageId(event.eventId());
        if (event.requestId() != null) {
            properties.setHeader(TicketEventTopology.REQUEST_ID_HEADER, event.requestId());
        }
        rabbitTemplate.send(TicketEventTopology.EXCHANGE, TicketEventTopology.STATUS_CHANGED_ROUTING_KEY,
                new Message(body, properties));
    }
}

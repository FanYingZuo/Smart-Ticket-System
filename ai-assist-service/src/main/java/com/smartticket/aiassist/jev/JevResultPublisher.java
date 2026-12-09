package com.smartticket.aiassist.jev;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * 發布「Jev 判斷結果」到 {@link TicketCreatedTopology#EXCHANGE}，routing key {@link #ROUTING_KEY}（architecture.md 5.2）。
 * 訊息持久化，messageId 為結果的 eventId，並帶 {@code X-Request-Id} header（沿用「工單已建立」事件的 request id）；
 * 沒有 request id 時不帶此 header。發布失敗（例如 RabbitMQ 不可用）原樣丟出，由消費端的重試策略處理。
 */
@Component
public class JevResultPublisher {

    /** 「Jev 判斷結果」的 routing key（architecture.md 5.2、9.6） */
    public static final String ROUTING_KEY = "ticket.jev.result";

    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    public JevResultPublisher(RabbitTemplate rabbitTemplate, ObjectMapper objectMapper) {
        this.rabbitTemplate = rabbitTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * @param requestId 已通過格式檢查的 request id，沒有時為 null
     */
    public void publish(JevResultMessage result, String requestId) {
        byte[] body;
        try {
            body = objectMapper.writeValueAsBytes(result);
        } catch (JsonProcessingException ex) {
            // 不帶原始例外：訊息可能含結果內容
            throw new IllegalStateException("Jev 判斷結果序列化失敗");
        }
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setMessageId(result.eventId());
        if (requestId != null) {
            properties.setHeader(TicketCreatedTopology.REQUEST_ID_HEADER, requestId);
        }
        rabbitTemplate.send(TicketCreatedTopology.EXCHANGE, ROUTING_KEY, new Message(body, properties));
    }
}

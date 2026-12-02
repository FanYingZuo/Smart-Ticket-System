package com.smartticket.ticket.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smartticket.ticket.entity.TicketStatus;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Iterator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RabbitTicketEventPublisherTest {

    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final RabbitTicketEventPublisher publisher = new RabbitTicketEventPublisher(rabbitTemplate, objectMapper);

    private static TicketStatusChangedEvent event(String requestId) {
        return new TicketStatusChangedEvent("0b0c7a3e-1111-4222-8333-444455556666", 7L, TicketStatus.ASSIGNED,
                TicketStatus.PENDING, "engineer_a", LocalDateTime.of(2026, 11, 20, 17, 30, 15), requestId);
    }

    @Test
    void sendsJsonToEventsExchangeWithStatusChangedRoutingKey() throws IOException {
        publisher.publish(event("req-1"));

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events"), eq("ticket.status.changed"), captor.capture());
        Message message = captor.getValue();
        assertThat(message.getMessageProperties().getContentType()).isEqualTo("application/json");
        assertThat(message.getMessageProperties().getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo("0b0c7a3e-1111-4222-8333-444455556666");
        assertThat((Object) message.getMessageProperties().getHeader("X-Request-Id")).isEqualTo("req-1");

        JsonNode json = objectMapper.readTree(new String(message.getBody(), StandardCharsets.UTF_8));
        assertThat(json.get("eventId").asText()).isEqualTo("0b0c7a3e-1111-4222-8333-444455556666");
        assertThat(json.get("ticketId").asLong()).isEqualTo(7L);
        assertThat(json.get("fromStatus").asText()).isEqualTo("ASSIGNED");
        assertThat(json.get("toStatus").asText()).isEqualTo("PENDING");
        assertThat(json.get("changedBy").asText()).isEqualTo("engineer_a");
        assertThat(json.get("changedAt").asText()).isEqualTo("2026-11-20T17:30:15");
        assertThat(json.get("requestId").asText()).isEqualTo("req-1");
    }

    /** 事件只含約定的欄位，不夾帶 Token 或其他資料。 */
    @Test
    void bodyContainsOnlyTheAgreedFields() throws IOException {
        publisher.publish(event("req-1"));

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(any(String.class), any(String.class), captor.capture());
        JsonNode json = objectMapper.readTree(captor.getValue().getBody());
        Iterator<String> names = json.fieldNames();
        List<String> fields = new java.util.ArrayList<>();
        names.forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder(
                "eventId", "ticketId", "fromStatus", "toStatus", "changedBy", "changedAt", "requestId");
    }

    @Test
    void omitsRequestIdHeader_whenNoRequestId() {
        publisher.publish(event(null));

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(any(String.class), any(String.class), captor.capture());
        assertThat(captor.getValue().getMessageProperties().getHeaders()).doesNotContainKey("X-Request-Id");
    }

    @Test
    void brokerFailure_propagatesToCaller() {
        doThrow(new AmqpConnectException(new java.net.ConnectException("refused")))
                .when(rabbitTemplate).send(any(String.class), any(String.class), any(Message.class));

        assertThatThrownBy(() -> publisher.publish(event("req-1"))).isInstanceOf(AmqpConnectException.class);
    }
}

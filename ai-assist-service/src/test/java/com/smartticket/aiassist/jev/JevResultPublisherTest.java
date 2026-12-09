package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/** 「Jev 判斷結果」的發布（architecture.md 5.2）：exchange、routing key、messageId、X-Request-Id 與 camelCase 欄位。 */
class JevResultPublisherTest {

    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final JevResultPublisher publisher = new JevResultPublisher(rabbitTemplate, new ObjectMapper());

    private static JevResultMessage result(String eventId) {
        return new JevResultMessage(eventId, 42L, true, null, new BigDecimal("3.00"), new BigDecimal("4.50"), null);
    }

    private Message capture() {
        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events"), eq("ticket.jev.result"), captor.capture());
        return captor.getValue();
    }

    @Test
    void publish_setsMessageIdToEventId_andPersistent() {
        String eventId = UUID.randomUUID().toString();

        publisher.publish(result(eventId), "req-7");

        Message message = capture();
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo(eventId);
        assertThat(message.getMessageProperties().getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(message.getMessageProperties().getContentType()).isEqualTo("application/json");
    }

    @Test
    void publish_withRequestId_setsXRequestIdHeader() {
        publisher.publish(result(UUID.randomUUID().toString()), "req-7");

        assertThat((String) capture().getMessageProperties().getHeader("X-Request-Id")).isEqualTo("req-7");
    }

    @Test
    void publish_withoutRequestId_omitsHeader() {
        publisher.publish(result(UUID.randomUUID().toString()), null);

        assertThat(capture().getMessageProperties().getHeaders()).doesNotContainKey("X-Request-Id");
    }

    /** 發布失敗（例如 RabbitMQ 不可用）原樣丟出，由消費端的重試策略處理，不在這裡吞掉。 */
    @Test
    void publish_brokerFailure_isRethrown() {
        doThrow(new AmqpConnectException(new java.io.IOException("broker down"))).when(rabbitTemplate)
                .send(eq("ticket.events"), eq("ticket.jev.result"), any(Message.class));

        assertThatThrownBy(() -> publisher.publish(result(UUID.randomUUID().toString()), "req-7"))
                .isInstanceOf(AmqpConnectException.class);
    }

    /** 每則結果訊息各自帶不同的 eventId 與 messageId（由呼叫端產生，發布器不重用）。 */
    @Test
    void publish_twoResults_haveTheirOwnMessageIds() {
        String first = UUID.randomUUID().toString();
        String second = UUID.randomUUID().toString();

        publisher.publish(result(first), null);
        publisher.publish(result(second), null);

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate, times(2)).send(eq("ticket.events"), eq("ticket.jev.result"), captor.capture());
        assertThat(captor.getAllValues()).extracting(m -> m.getMessageProperties().getMessageId())
                .containsExactly(first, second);
    }

    /** JSON 欄位為 camelCase；判斷失敗的項目為 null；分數以兩位小數送出。 */
    @Test
    void publish_bodyUsesCamelCaseFields_nullsAndTwoDecimalScores() throws Exception {
        String eventId = UUID.randomUUID().toString();

        publisher.publish(result(eventId), null);

        JsonNode json = new ObjectMapper().readTree(capture().getBody());
        assertThat(json.fieldNames()).toIterable().containsExactlyInAnyOrder("eventId", "ticketId",
                "needsEscalation", "securityIncident", "difficultyScore", "urgencyScore", "impactScore");
        assertThat(json.get("eventId").asText()).isEqualTo(eventId);
        assertThat(json.get("ticketId").asLong()).isEqualTo(42L);
        assertThat(json.get("needsEscalation").asBoolean()).isTrue();
        assertThat(json.get("securityIncident").isNull()).isTrue();
        assertThat(new String(capture().getBody(), StandardCharsets.UTF_8))
                .contains("\"difficultyScore\":3.00", "\"urgencyScore\":4.50", "\"impactScore\":null");
    }
}

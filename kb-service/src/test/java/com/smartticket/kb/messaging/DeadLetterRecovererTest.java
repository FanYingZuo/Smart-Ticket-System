package com.smartticket.kb.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** 死信處理（architecture.md 9.6）：原訊息送到死信 exchange，附上失敗原因與例外類型。 */
class DeadLetterRecovererTest {

    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final DeadLetterRecoverer recoverer = new DeadLetterRecoverer(rabbitTemplate,
            "ticket.events.dlx", "kb.ticket-closed.dead", "kb.ticket-closed.dlq");

    private static Message message() {
        MessageProperties properties = new MessageProperties();
        properties.setMessageId("5e6f7a8b-1111-4222-8333-444455556677");
        properties.setHeader("X-Request-Id", "req-9");
        return new Message("{\"eventId\":\"x\"}".getBytes(), properties);
    }

    @Test
    void sendsOriginalMessageToDeadLetterExchange_withFailureHeaders() {
        Message message = message();

        recoverer.recover(message, new ListenerExecutionFailedException("failed", new IllegalStateException("x"),
                message));

        verify(rabbitTemplate).send(eq("ticket.events.dlx"), eq("kb.ticket-closed.dead"), eq(message));
        String type = (String) message.getMessageProperties().getHeader(DeadLetterRecoverer.FAILURE_TYPE_HEADER);
        assertThat(type).isEqualTo("IllegalStateException");
        String reason = (String) message.getMessageProperties().getHeader(DeadLetterRecoverer.FAILURE_REASON_HEADER);
        assertThat(reason).contains("已重試 3 次");
        String failedAt = (String) message.getMessageProperties().getHeader(DeadLetterRecoverer.FAILED_AT_HEADER);
        assertThat(failedAt).isNotBlank();
        assertThat(message.getMessageProperties().getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
    }

    @Test
    void poisonMessage_reasonSaysNotRetried() {
        Message message = message();

        recoverer.recover(message, new PoisonMessageException("訊息的 ticketId 不是整數"));

        String reason = (String) message.getMessageProperties().getHeader(DeadLetterRecoverer.FAILURE_REASON_HEADER);
        assertThat(reason).contains("未重試").contains("ticketId 不是整數");
        String type = (String) message.getMessageProperties().getHeader(DeadLetterRecoverer.FAILURE_TYPE_HEADER);
        assertThat(type).isEqualTo("PoisonMessageException");
    }

    /** 死信發布失敗：改以 reject（不放回）交給 broker，不丟失訊息。 */
    @Test
    void deadLetterPublishFailure_rejectsWithoutRequeue() {
        doThrow(new RuntimeException("broker down")).when(rabbitTemplate)
                .send(any(String.class), any(String.class), any(Message.class));

        assertThatThrownBy(() -> recoverer.recover(message(), new PoisonMessageException("x")))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
    }
}

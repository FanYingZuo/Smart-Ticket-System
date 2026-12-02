package com.smartticket.notification.messaging;

import com.smartticket.notification.config.EventTopology;
import com.smartticket.notification.service.PoisonMessageException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;

import java.net.ConnectException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class DeadLetterRecovererTest {

    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:30:15Z"), ZoneId.of("Asia/Taipei"));
    private final DeadLetterRecoverer recoverer = new DeadLetterRecoverer(rabbitTemplate, clock, 3);

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    private static Message message() {
        MessageProperties properties = new MessageProperties();
        properties.setMessageId("0b0c7a3e-1111-4222-8333-444455556666");
        properties.setHeader("X-Request-Id", "req-1");
        return new Message("{\"original\":true}".getBytes(), properties);
    }

    private Message sent() {
        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events.dlx"), eq("notification.ticket-status-changed.dead"),
                captor.capture());
        return captor.getValue();
    }

    @Test
    void retriesExhausted_republishesToDeadLetterExchange_withOriginalBodyAndReason() {
        Message message = message();
        Throwable cause = new ListenerExecutionFailedException("wrapper",
                new IllegalStateException("password=hunter2 jdbc:mysql://db"), message);

        recoverer.recover(message, cause);

        Message republished = sent();
        assertThat(new String(republished.getBody())).isEqualTo("{\"original\":true}");
        MessageProperties properties = republished.getMessageProperties();
        assertThat((Object) properties.getHeader(EventTopology.FAILURE_REASON_HEADER))
                .isEqualTo("處理失敗，已重試 3 次仍失敗");
        assertThat((Object) properties.getHeader(EventTopology.FAILURE_TYPE_HEADER))
                .isEqualTo("IllegalStateException");
        assertThat((Object) properties.getHeader(EventTopology.FAILED_AT_HEADER))
                .isEqualTo("2026-11-20T17:30:15");
        assertThat((Object) properties.getHeader("X-Request-Id")).isEqualTo("req-1");
        assertThat(properties.getMessageId()).isEqualTo("0b0c7a3e-1111-4222-8333-444455556666");
        assertThat(properties.getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
    }

    /** 失敗原因 header 不含例外原文，避免帶出連線字串、密碼等敏感內容。 */
    @Test
    void headers_doNotContainExceptionMessageOrStackTrace() {
        Message message = message();

        recoverer.recover(message, new IllegalStateException("password=hunter2 jdbc:mysql://db"));

        sent().getMessageProperties().getHeaders().forEach((name, value) -> {
            assertThat(String.valueOf(value)).doesNotContain("hunter2").doesNotContain("jdbc:mysql");
            assertThat(name).doesNotContain("stacktrace").doesNotContain("exception-message");
        });
    }

    @Test
    void poisonMessage_recordsPoisonReason_notRetryCount() {
        Message message = message();
        Throwable cause = new ListenerExecutionFailedException("wrapper",
                new PoisonMessageException("訊息不是合法的事件 JSON"), message);

        recoverer.recover(message, cause);

        MessageProperties properties = sent().getMessageProperties();
        assertThat((Object) properties.getHeader(EventTopology.FAILURE_REASON_HEADER))
                .isEqualTo("訊息無法處理，未重試：訊息不是合法的事件 JSON");
        assertThat((Object) properties.getHeader(EventTopology.FAILURE_TYPE_HEADER))
                .isEqualTo("PoisonMessageException");
    }

    @Test
    void republishFailure_fallsBackToRejectWithoutRequeue() {
        doThrow(new AmqpConnectException(new ConnectException("refused")))
                .when(rabbitTemplate).send(any(String.class), any(String.class), any(Message.class));

        assertThatThrownBy(() -> recoverer.recover(message(), new IllegalStateException("x")))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
    }

    @Test
    void mdcIsRestored_afterRecovering() {
        MDC.put("requestId", "other-request");

        recoverer.recover(message(), new IllegalStateException("x"));

        assertThat(MDC.get("requestId")).isEqualTo("other-request");
    }

    @Test
    void mdcIsNotLeaked_whenNoneBefore() {
        recoverer.recover(message(), new IllegalStateException("x"));

        assertThat(MDC.get("requestId")).isNull();
    }
}

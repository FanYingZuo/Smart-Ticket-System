package com.smartticket.dashboard.messaging;

import com.smartticket.dashboard.config.EventTopology;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;
import org.slf4j.MDC;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** 死信處理（architecture.md 6.4、9.6）：原訊息、失敗原因 header，送到死信 exchange。 */
class DeadLetterRecovererTest {

    /** 固定在 UTC 12:00，對應 Asia/Taipei 20:00；死信時間必須是 Asia/Taipei。 */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC);

    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final DeadLetterRecoverer recoverer = new DeadLetterRecoverer(rabbitTemplate, CLOCK, 3);

    /** getHeader 是泛型方法，直接放進 assertThat 會有多載歧義，因此明確轉型。 */
    private static String header(MessageProperties properties, String name) {
        return (String) properties.getHeader(name);
    }

    private static Message message(String requestId) {
        MessageProperties properties = new MessageProperties();
        properties.setMessageId("msg-1");
        if (requestId != null) {
            properties.setHeader(EventTopology.REQUEST_ID_HEADER, requestId);
        }
        return new Message("{\"eventId\":\"x\"}".getBytes(), properties);
    }

    @Test
    void poisonMessage_isSentToDeadLetterExchangeWithReasonHeaders() {
        Message message = message(null);

        recoverer.recover(message, new ListenerExecutionFailedException("失敗", new PoisonMessageException("壞訊息"),
                message));

        verify(rabbitTemplate).send(eq(EventTopology.DEAD_LETTER_EXCHANGE),
                eq(EventTopology.DEAD_LETTER_ROUTING_KEY), eq(message));
        MessageProperties properties = message.getMessageProperties();
        assertThat(header(properties, EventTopology.FAILURE_REASON_HEADER))
                .isEqualTo("訊息無法處理，未重試：壞訊息");
        assertThat(header(properties, EventTopology.FAILURE_TYPE_HEADER)).isEqualTo("PoisonMessageException");
        // 失敗時間以 Asia/Taipei 記錄，不依賴 JVM 預設時區
        assertThat(header(properties, EventTopology.FAILED_AT_HEADER)).isEqualTo("2026-12-08T20:00");
        assertThat(properties.getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
    }

    @Test
    void exhaustedRetries_recordRetryCountAndOriginalExceptionType() {
        Message message = message(null);

        recoverer.recover(message, new IllegalStateException("db down"));

        MessageProperties properties = message.getMessageProperties();
        assertThat(header(properties, EventTopology.FAILURE_REASON_HEADER))
                .isEqualTo("處理失敗，已重試 3 次仍失敗");
        assertThat(header(properties, EventTopology.FAILURE_TYPE_HEADER)).isEqualTo("IllegalStateException");
    }

    @Test
    void mdcIsRestoredAfterRecoveryEvenWhenMessageCarriesRequestId() {
        Message message = message("req-42");
        AtomicReference<String> requestIdDuringSend = new AtomicReference<>();
        doAnswer(invocation -> {
            // 發送死信時仍在處理中，MDC 須帶著訊息的 request id，發送時的 log 才查得到
            requestIdDuringSend.set(MDC.get("requestId"));
            return null;
        }).when(rabbitTemplate).send(anyString(), anyString(), any(Message.class));

        recoverer.recover(message, new IllegalStateException("db down"));

        assertThat(requestIdDuringSend.get()).isEqualTo("req-42");
        // 處理完畢後 MDC 必須恢復原狀（執行緒會重用）
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void whenDeadLetterPublishFails_messageIsRejectedWithoutRequeue() {
        Message message = message(null);
        doThrow(new IllegalStateException("broker down")).when(rabbitTemplate)
                .send(anyString(), anyString(), any(Message.class));

        assertThatThrownBy(() -> recoverer.recover(message, new IllegalStateException("db down")))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
    }
}

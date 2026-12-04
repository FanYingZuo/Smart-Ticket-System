package com.smartticket.ticket.messaging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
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

/** 重試用完或毒訊息時移入死信佇列（比照 notification-service），目的地為 Jev 判斷結果的死信佇列。 */
class DeadLetterRecovererTest {

    private static final String MESSAGE_ID = "0b0c7a3e-1111-4222-8333-444455556666";

    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    // 時鐘帶 UTC：x-failed-at 仍須換算成 Asia/Taipei 當地時間
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:30:15Z"), ZoneId.of("UTC"));
    private final DeadLetterRecoverer recoverer = new DeadLetterRecoverer(rabbitTemplate, clock, 3,
            "ticket.events.dlx", "ticket.jev-result.dead", "ticket.jev-result.dlq");

    private ListAppender<ILoggingEvent> logAppender;
    private Logger recovererLogger;

    @BeforeEach
    void setUp() {
        recovererLogger = (Logger) LoggerFactory.getLogger(DeadLetterRecoverer.class);
        logAppender = new ListAppender<>() {
            @Override
            protected void append(ILoggingEvent event) {
                // 記錄當下就取出 MDC：recover 結束後 MDC 已還原
                event.prepareForDeferredProcessing();
                super.append(event);
            }
        };
        logAppender.start();
        recovererLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        recovererLogger.detachAppender(logAppender);
        MDC.clear();
    }

    private static Message message() {
        MessageProperties properties = new MessageProperties();
        properties.setMessageId(MESSAGE_ID);
        properties.setHeader("X-Request-Id", "req-1");
        return new Message("{\"original\":true}".getBytes(), properties);
    }

    private Message sent() {
        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events.dlx"), eq("ticket.jev-result.dead"), captor.capture());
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
        assertThat((Object) properties.getHeader(DeadLetterRecoverer.FAILURE_REASON_HEADER))
                .isEqualTo("處理失敗，已重試 3 次仍失敗");
        assertThat((Object) properties.getHeader(DeadLetterRecoverer.FAILURE_TYPE_HEADER))
                .isEqualTo("IllegalStateException");
        assertThat((Object) properties.getHeader(DeadLetterRecoverer.FAILED_AT_HEADER))
                .isEqualTo("2026-11-20T17:30:15");
        assertThat((Object) properties.getHeader("X-Request-Id")).isEqualTo("req-1");
        assertThat(properties.getMessageId()).isEqualTo(MESSAGE_ID);
        assertThat(properties.getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
    }

    /** 失敗原因 header 不含例外原文，避免帶出連線字串、密碼等敏感內容。 */
    @Test
    void headers_doNotContainExceptionMessageOrStackTrace() {
        recoverer.recover(message(), new IllegalStateException("password=hunter2 jdbc:mysql://db"));

        sent().getMessageProperties().getHeaders().forEach((name, value) -> {
            assertThat(String.valueOf(value)).doesNotContain("hunter2").doesNotContain("jdbc:mysql");
            assertThat(name).doesNotContain("stacktrace").doesNotContain("exception-message");
        });
    }

    @Test
    void poisonMessage_recordsPoisonReason_notRetryCount() {
        Message message = message();
        Throwable cause = new ListenerExecutionFailedException("wrapper",
                new PoisonMessageException("訊息不是合法的 JSON"), message);

        recoverer.recover(message, cause);

        MessageProperties properties = sent().getMessageProperties();
        assertThat((Object) properties.getHeader(DeadLetterRecoverer.FAILURE_REASON_HEADER))
                .isEqualTo("訊息無法處理，未重試：訊息不是合法的 JSON");
        assertThat((Object) properties.getHeader(DeadLetterRecoverer.FAILURE_TYPE_HEADER))
                .isEqualTo("PoisonMessageException");
    }

    /** 移入死信佇列的 ERROR 帶訊息的 request id，可查到去了哪個死信佇列；不含例外原文與訊息內容。 */
    @Test
    void errorLog_namesDeadLetterQueue_andCarriesRequestId_withoutContent() {
        recoverer.recover(message(), new IllegalStateException("password=hunter2"));

        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.ERROR);
            assertThat(entry.getFormattedMessage())
                    .contains("ticket.jev-result.dlq", "messageId=" + MESSAGE_ID, "IllegalStateException")
                    .doesNotContain("hunter2", "original");
            assertThat(entry.getThrowableProxy()).isNull();
            assertThat(entry.getMDCPropertyMap()).containsEntry("requestId", "req-1");
        });
    }

    /** messageId、request id 格式不合法時不寫進 log（避免任意內容污染 log）。 */
    @Test
    void invalidMessageIdAndRequestId_areNotLogged() {
        MessageProperties properties = new MessageProperties();
        properties.setMessageId("forged\nline");
        properties.setHeader("X-Request-Id", "bad id\nforged");

        recoverer.recover(new Message("x".getBytes(), properties), new IllegalStateException("x"));

        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getFormattedMessage()).doesNotContain("forged").contains("messageId=null");
            assertThat(entry.getMDCPropertyMap()).doesNotContainKey("requestId");
        });
    }

    @Test
    void republishFailure_fallsBackToRejectWithoutRequeue() {
        doThrow(new AmqpConnectException(new ConnectException("refused")))
                .when(rabbitTemplate).send(any(String.class), any(String.class), any(Message.class));

        assertThatThrownBy(() -> recoverer.recover(message(), new IllegalStateException("x")))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThat(logAppender.list).singleElement().satisfies(entry ->
                assertThat(entry.getFormattedMessage()).contains("reject", "AmqpConnectException"));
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

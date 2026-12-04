package com.smartticket.ticket.jev;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.smartticket.ticket.messaging.ConsumerRetry;
import com.smartticket.ticket.messaging.ConsumerRetryProperties;
import com.smartticket.ticket.messaging.DeadLetterRecoverer;
import com.smartticket.ticket.repository.TicketRepository;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.CannotCreateTransactionException;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 消費失敗時訊息去哪裡（architecture.md 5.2 失敗處理、第 7 節）：監聽器 → Handler → Service 實際串接，
 * 套上與容器相同的重試攔截器與死信 recoverer，不需要 RabbitMQ。
 * 以和容器相同的方式把攔截器套在 {@code invokeListener(Channel, Message)} 上，監聽器丟出的例外包成
 * {@link ListenerExecutionFailedException}。
 */
class JevResultFailureFlowTest {

    private static final String EVENT_ID = "0b0c7a3e-1111-4222-8333-444455556666";
    private static final String VALID = "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":7,"
            + "\"needsEscalation\":true,\"securityIncident\":false,"
            + "\"difficultyScore\":3.5,\"urgencyScore\":4,\"impactScore\":2.25}";

    /** 對應容器內部呼叫監聽器的介面形狀：攔截器的 recoverer 以第二個參數為 Message。 */
    interface Delegate {
        void invokeListener(Channel channel, Message message) throws Exception;
    }

    private final TicketRepository ticketRepository = mock(TicketRepository.class);
    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final AtomicInteger attempts = new AtomicInteger();
    private final Delegate container = container();

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    private Delegate container() {
        JevResultListener listener = new JevResultListener(
                new JevResultHandler(new ObjectMapper(), new JevResultService(ticketRepository)));
        Delegate target = (channel, message) -> {
            attempts.incrementAndGet();
            try {
                listener.onMessage(message);
            } catch (RuntimeException ex) {
                throw new ListenerExecutionFailedException("Listener threw exception", ex, message);
            }
        };
        ConsumerRetryProperties properties = new ConsumerRetryProperties();
        properties.setInitialInterval(Duration.ofMillis(1));
        properties.setMaxInterval(Duration.ofMillis(5));
        DeadLetterRecoverer recoverer = new DeadLetterRecoverer(rabbitTemplate,
                Clock.fixed(Instant.parse("2026-12-04T01:00:00Z"), ZoneId.of("Asia/Taipei")),
                properties.getMaxRetries(), JevResultTopology.DEAD_LETTER_EXCHANGE,
                JevResultTopology.DEAD_LETTER_ROUTING_KEY, JevResultTopology.DEAD_LETTER_QUEUE);
        MethodInterceptor interceptor = ConsumerRetry.interceptor(properties, recoverer);
        ProxyFactory factory = new ProxyFactory(target);
        factory.addAdvice(interceptor);
        return (Delegate) factory.getProxy();
    }

    private static Message message(String body) {
        MessageProperties properties = new MessageProperties();
        properties.setMessageId(EVENT_ID);
        properties.setHeader("X-Request-Id", "req-flow");
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }

    private Message deadLettered() {
        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("ticket.events.dlx"), eq("ticket.jev-result.dead"), captor.capture());
        return captor.getValue();
    }

    @Test
    void success_isProcessedOnce_andNotDeadLettered() throws Exception {
        when(ticketRepository.updateJevResult(anyLong(), any(), any(), any(), any(), any())).thenReturn(1);

        container.invokeListener(null, message(VALID));

        assertThat(attempts).hasValue(1);
        verify(rabbitTemplate, never()).send(anyString(), anyString(), any(Message.class));
    }

    /** 找不到工單：記 WARN 後正常結束，訊息確認後丟棄，不重試也不進死信佇列。 */
    @Test
    void unknownTicket_isDiscarded_withoutRetryOrDeadLetter() throws Exception {
        when(ticketRepository.updateJevResult(anyLong(), any(), any(), any(), any(), any())).thenReturn(0);

        container.invokeListener(null, message(VALID));

        assertThat(attempts).hasValue(1);
        verify(rabbitTemplate, never()).send(anyString(), anyString(), any(Message.class));
    }

    /** 毒訊息：不重試，第一次失敗就移入 ticket.jev-result.dlq，原內容不變並附上失敗原因。 */
    @Test
    void poisonMessage_goesToDeadLetterQueue_withoutRetry() throws Exception {
        String body = VALID.replace("\"needsEscalation\":true", "\"needsEscalation\":\"true\"");

        container.invokeListener(null, message(body));

        assertThat(attempts).hasValue(1);
        verify(ticketRepository, never()).updateJevResult(anyLong(), any(), any(), any(), any(), any());
        Message deadLettered = deadLettered();
        assertThat(new String(deadLettered.getBody(), StandardCharsets.UTF_8)).isEqualTo(body);
        assertThat((Object) deadLettered.getMessageProperties().getHeader("x-failure-reason"))
                .isEqualTo("訊息無法處理，未重試：訊息的 needsEscalation 不是布林值");
        assertThat((Object) deadLettered.getMessageProperties().getHeader("x-failure-type"))
                .isEqualTo("PoisonMessageException");
    }

    /** 資料庫錯誤：重試 3 次（共處理 4 次）仍失敗，移入 ticket.jev-result.dlq。 */
    @Test
    void databaseFailure_isRetriedThreeTimes_thenGoesToDeadLetterQueue() throws Exception {
        when(ticketRepository.updateJevResult(anyLong(), any(), any(), any(), any(), any()))
                .thenThrow(new CannotCreateTransactionException("db down"));

        container.invokeListener(null, message(VALID));

        assertThat(attempts).hasValue(4);
        verify(ticketRepository, times(4)).updateJevResult(anyLong(), any(), any(), any(), any(), any());
        Message deadLettered = deadLettered();
        assertThat(new String(deadLettered.getBody(), StandardCharsets.UTF_8)).isEqualTo(VALID);
        assertThat((Object) deadLettered.getMessageProperties().getHeader("x-failure-reason"))
                .isEqualTo("處理失敗，已重試 3 次仍失敗");
        assertThat((Object) deadLettered.getMessageProperties().getHeader("x-failure-type"))
                .isEqualTo("CannotCreateTransactionException");
        assertThat((Object) deadLettered.getMessageProperties().getHeader("X-Request-Id")).isEqualTo("req-flow");
    }

    /** 暫時性錯誤在重試內恢復：寫入成功，不進死信佇列。 */
    @Test
    void transientFailure_recoversWithinRetries() throws Exception {
        when(ticketRepository.updateJevResult(anyLong(), any(), any(), any(), any(), any()))
                .thenThrow(new CannotCreateTransactionException("db down"))
                .thenReturn(1);

        container.invokeListener(null, message(VALID));

        assertThat(attempts).hasValue(2);
        verify(rabbitTemplate, never()).send(anyString(), anyString(), any(Message.class));
    }
}

package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.messaging.ConsumerRetry;
import com.smartticket.aiassist.messaging.PoisonMessageException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.aop.framework.ProxyFactory;

/**
 * 消費失敗的處理（architecture.md 5.2、第 7 節）：發布失敗重試 3 次（1s、2s、4s）並再次呼叫 Jev，
 * 用完或毒訊息後交給死信 recoverer。以容器相同的方式把攔截器套在監聽方法上，不需要 RabbitMQ。
 */
class TicketCreatedRetryTest {

    /** 對應容器內部呼叫監聽器的介面形狀：攔截器的 recoverer 以第二個參數為 Message。 */
    interface Delegate {
        void invokeListener(Object channel, Message message) throws Exception;
    }

    private static final String EVENT_ID = "3f1c2b8e-1111-4222-8333-444455556666";
    private static final String VALID_BODY = "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":42,\"title\":\"標題\"}";
    private static final String JEV_OK = "{\"answers\":{"
            + "\"needs_escalation\":{\"type\":\"noul\",\"noul\":0.9},"
            + "\"security_incident\":{\"type\":\"noul\",\"noul\":0.2},"
            + "\"difficulty\":{\"type\":\"score\",\"score\":3},"
            + "\"urgency\":{\"type\":\"score\",\"score\":4},"
            + "\"impact\":{\"type\":\"score\",\"score\":2}}}";

    private final JevClient client = mock(JevClient.class);
    private final JevResultPublisher publisher = mock(JevResultPublisher.class);
    private final AtomicInteger attempts = new AtomicInteger();
    private final List<Throwable> recovered = new ArrayList<>();
    /** 重試之間實際「等待」的毫秒數：以假的 Sleeper 記錄，不真的睡眠，測試不依賴時間。 */
    private final List<Long> sleeps = new ArrayList<>();

    private TicketCreatedHandler handler() {
        JevAssessmentService assessment = new JevAssessmentService(
                new JevProperties("test-fake-key", null, null, 0.7, null), client,
                new JevConverter(new ObjectMapper()));
        return new TicketCreatedHandler(new ObjectMapper(), assessment, publisher);
    }

    private Delegate proxied(TicketCreatedHandler handler) {
        Delegate target = (channel, message) -> {
            attempts.incrementAndGet();
            handler.handle(message.getBody(), null);
        };
        MessageRecoverer recoverer = (message, cause) -> recovered.add(cause);
        MethodInterceptor interceptor = ConsumerRetry.interceptor(recoverer, sleeps::add);
        ProxyFactory factory = new ProxyFactory(target);
        factory.addAdvice(interceptor);
        return (Delegate) factory.getProxy();
    }

    private static Message message(String body) {
        return new Message(body.getBytes(StandardCharsets.UTF_8), new MessageProperties());
    }

    @Test
    void retryPolicy_isThreeRetriesWithOneTwoFourSeconds() {
        assertThat(ConsumerRetry.MAX_RETRIES).isEqualTo(3);
        assertThat(ConsumerRetry.INITIAL_INTERVAL_MS).isEqualTo(1_000);
        assertThat(ConsumerRetry.MULTIPLIER).isEqualTo(2.0);
        assertThat(ConsumerRetry.MAX_INTERVAL_MS).isEqualTo(4_000);
    }

    /** 發布失敗一次後成功：重試時再呼叫一次 Jev，不進死信。 */
    @Test
    void publishFailureThenSuccess_retriesAndCallsJevAgain_notRecovered() throws Exception {
        when(client.call(any())).thenReturn(JEV_OK.getBytes(StandardCharsets.UTF_8));
        doThrow(new IllegalStateException("broker down")).doNothing().when(publisher).publish(any(), any());

        proxied(handler()).invokeListener(null, message(VALID_BODY));

        assertThat(attempts).hasValue(2);
        verify(client, times(2)).call(any());
        verify(publisher, times(2)).publish(any(), any());
        assertThat(recovered).isEmpty();
        assertThat(sleeps).containsExactly(1_000L);
    }

    /** 發布一直失敗：總共處理 4 次（重試 3 次）後交給 recoverer。 */
    @Test
    void publishAlwaysFails_isRetriedThreeTimes_thenRecovered() throws Exception {
        when(client.call(any())).thenReturn(JEV_OK.getBytes(StandardCharsets.UTF_8));
        doThrow(new IllegalStateException("broker down")).when(publisher).publish(any(), any());

        proxied(handler()).invokeListener(null, message(VALID_BODY));

        assertThat(attempts).hasValue(4);
        verify(client, times(4)).call(any());
        assertThat(recovered).singleElement().isInstanceOf(IllegalStateException.class);
        // 三次重試之間依序等待 1s、2s、4s
        assertThat(sleeps).containsExactly(1_000L, 2_000L, 4_000L);
    }

    /** 毒訊息不重試，第一次失敗就交給 recoverer，不呼叫 Jev、不發布。 */
    @Test
    void poisonMessage_isNotRetried_andRecoveredImmediately() throws Exception {
        proxied(handler()).invokeListener(null, message("{\"ticketId\":42}"));

        assertThat(attempts).hasValue(1);
        assertThat(recovered).singleElement().isInstanceOf(PoisonMessageException.class);
        assertThat(sleeps).isEmpty();
        verify(client, never()).call(any());
        verify(publisher, never()).publish(any(), any());
    }

    /** Jev 失敗不算消費失敗：結果含 null 照樣發布，不重試、不進死信。 */
    @Test
    void jevFailure_isNotAConsumptionFailure() throws Exception {
        when(client.call(any())).thenThrow(new JevCallException(JevFailureType.TIMEOUT));

        proxied(handler()).invokeListener(null, message(VALID_BODY));

        assertThat(attempts).hasValue(1);
        assertThat(recovered).isEmpty();
        assertThat(sleeps).isEmpty();
        verify(client, times(1)).call(any());
        verify(publisher, times(1)).publish(any(), any());
    }
}

package com.smartticket.ticket.messaging;

import com.rabbitmq.client.Channel;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.CannotCreateTransactionException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 重試策略（architecture.md 第 7 節，比照 notification-service）：第一次失敗後最多再重試 3 次，
 * 仍失敗交給 recoverer（進死信佇列）；毒訊息不重試。
 * 以和容器相同的方式把攔截器套在 {@code invokeListener(Channel, Message)} 上（recoverer 取第二個參數為訊息）。
 */
class ConsumerRetryTest {

    /** 對應容器內部呼叫監聽器的介面形狀：攔截器的 recoverer 以第二個參數為 Message。 */
    interface Delegate {
        void invokeListener(Channel channel, Message message) throws Exception;
    }

    private final Message message = new Message("body".getBytes(), new MessageProperties());
    private final List<Throwable> recovered = new ArrayList<>();
    private final AtomicInteger attempts = new AtomicInteger();

    private ConsumerRetryProperties fastProperties() {
        ConsumerRetryProperties properties = new ConsumerRetryProperties();
        properties.setInitialInterval(Duration.ofMillis(1));
        properties.setMaxInterval(Duration.ofMillis(5));
        return properties;
    }

    private Delegate proxyFailing(ConsumerRetryProperties properties, int failuresBeforeSuccess, Throwable failure) {
        Delegate target = (channel, msg) -> {
            if (attempts.incrementAndGet() <= failuresBeforeSuccess) {
                throw new ListenerExecutionFailedException("listener failed", failure, msg);
            }
        };
        MessageRecoverer recoverer = (msg, cause) -> recovered.add(cause);
        MethodInterceptor interceptor = ConsumerRetry.interceptor(properties, recoverer);
        ProxyFactory factory = new ProxyFactory(target);
        factory.addAdvice(interceptor);
        return (Delegate) factory.getProxy();
    }

    @Test
    void defaults_threeRetriesWithDoublingIntervals() {
        ConsumerRetryProperties defaults = new ConsumerRetryProperties();

        assertThat(defaults.getMaxRetries()).isEqualTo(3);
        assertThat(defaults.getInitialInterval()).isEqualTo(Duration.ofSeconds(1));
        assertThat(defaults.getMultiplier()).isEqualTo(2.0);
        assertThat(defaults.getMaxInterval()).isEqualTo(Duration.ofSeconds(10));
    }

    /** 例如資料庫錯誤：重試 3 次後交給 recoverer。 */
    @Test
    void databaseFailure_isRetriedThreeTimes_thenRecovered() throws Exception {
        Delegate delegate = proxyFailing(fastProperties(), Integer.MAX_VALUE,
                new CannotCreateTransactionException("db down"));

        delegate.invokeListener(null, message);

        // 第一次處理 + 3 次重試
        assertThat(attempts).hasValue(4);
        assertThat(recovered).singleElement().isInstanceOf(ListenerExecutionFailedException.class);
    }

    @Test
    void failureThenSuccess_isNotRecovered() throws Exception {
        Delegate delegate = proxyFailing(fastProperties(), 2, new IllegalStateException("db down"));

        delegate.invokeListener(null, message);

        assertThat(attempts).hasValue(3);
        assertThat(recovered).isEmpty();
    }

    @Test
    void success_isProcessedOnce() throws Exception {
        Delegate delegate = proxyFailing(fastProperties(), 0, new IllegalStateException("unused"));

        delegate.invokeListener(null, message);

        assertThat(attempts).hasValue(1);
        assertThat(recovered).isEmpty();
    }

    @Test
    void poisonMessage_isNotRetried_andRecoveredImmediately() throws Exception {
        Delegate delegate = proxyFailing(fastProperties(), Integer.MAX_VALUE,
                new PoisonMessageException("訊息不是合法的 JSON"));

        delegate.invokeListener(null, message);

        assertThat(attempts).hasValue(1);
        assertThat(recovered).hasSize(1);
    }

    @Test
    void maxRetriesIsConfigurable() throws Exception {
        ConsumerRetryProperties properties = fastProperties();
        properties.setMaxRetries(1);
        Delegate delegate = proxyFailing(properties, Integer.MAX_VALUE, new IllegalStateException("db down"));

        delegate.invokeListener(null, message);

        assertThat(attempts).hasValue(2);
        assertThat(recovered).hasSize(1);
    }

    /** 間隔依倍數遞增（預設 1s、2s、4s）：以實際等待時間驗證遞增趨勢，使用較短的單位避免測試過慢。 */
    @Test
    void intervalsGrowByMultiplier() throws Exception {
        ConsumerRetryProperties properties = new ConsumerRetryProperties();
        properties.setInitialInterval(Duration.ofMillis(40));
        properties.setMaxInterval(Duration.ofSeconds(1));
        Delegate delegate = proxyFailing(properties, Integer.MAX_VALUE, new IllegalStateException("db down"));

        long start = System.nanoTime();
        delegate.invokeListener(null, message);
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        // 40 + 80 + 160 = 280 ms 的等待
        assertThat(elapsedMillis).isGreaterThanOrEqualTo(270);
        assertThat(attempts).hasValue(4);
    }
}

package com.smartticket.dashboard.messaging;

import com.rabbitmq.client.Channel;
import com.smartticket.dashboard.config.RetryProperties;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;
import org.springframework.aop.framework.ProxyFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 重試策略（architecture.md 6.4）：第一次失敗後最多再重試 3 次，仍失敗交給 recoverer（進死信佇列）；毒訊息不重試。
 * 以和容器相同的方式把攔截器套在 {@code invokeListener(Channel, Message)} 上。
 */
class ConsumerRetryTest {

    /** 對應容器內部呼叫監聽器的介面形狀：攔截器的 recoverer 以第二個參數為 Message。 */
    interface Delegate {
        void invokeListener(Channel channel, Message message) throws Exception;
    }

    private final Message message = new Message("body".getBytes(), new MessageProperties());
    private final List<Throwable> recovered = new ArrayList<>();
    private final AtomicInteger attempts = new AtomicInteger();

    private static RetryProperties fastProperties() {
        RetryProperties properties = new RetryProperties();
        properties.setInitialInterval(Duration.ofMillis(1));
        properties.setMaxInterval(Duration.ofMillis(5));
        return properties;
    }

    private Delegate proxyFailing(RetryProperties properties, int failuresBeforeSuccess, Throwable failure) {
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
        RetryProperties defaults = new RetryProperties();

        assertThat(defaults.getMaxRetries()).isEqualTo(3);
        assertThat(defaults.getInitialInterval()).isEqualTo(Duration.ofSeconds(1));
        assertThat(defaults.getMultiplier()).isEqualTo(2.0);
    }

    @Test
    void persistentFailure_isRetriedThreeTimes_thenRecovered() throws Exception {
        Delegate delegate = proxyFailing(fastProperties(), Integer.MAX_VALUE, new IllegalStateException("db down"));

        delegate.invokeListener(null, message);

        // 第一次處理 + 3 次重試
        assertThat(attempts).hasValue(4);
        assertThat(recovered).hasSize(1);
    }

    @Test
    void failureThenSuccess_isNotRecovered() throws Exception {
        Delegate delegate = proxyFailing(fastProperties(), 2, new IllegalStateException("db down"));

        delegate.invokeListener(null, message);

        assertThat(attempts).hasValue(3);
        assertThat(recovered).isEmpty();
    }

    @Test
    void poisonMessage_isNotRetried_andRecoveredImmediately() throws Exception {
        Delegate delegate = proxyFailing(fastProperties(), Integer.MAX_VALUE,
                new PoisonMessageException("壞訊息"));

        delegate.invokeListener(null, message);

        assertThat(attempts).hasValue(1);
        assertThat(recovered).hasSize(1);
    }

    @Test
    void maxRetriesIsConfigurable() throws Exception {
        RetryProperties properties = fastProperties();
        properties.setMaxRetries(1);
        Delegate delegate = proxyFailing(properties, Integer.MAX_VALUE, new IllegalStateException("db down"));

        delegate.invokeListener(null, message);

        assertThat(attempts).hasValue(2);
        assertThat(recovered).hasSize(1);
    }
}

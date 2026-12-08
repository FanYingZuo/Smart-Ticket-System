package com.smartticket.kb.messaging;

import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.CannotCreateTransactionException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 重試策略（architecture.md 5.1、第 7 節）：第一次失敗後最多再重試 3 次（1s、2s、4s），仍失敗交給 recoverer；
 * 毒訊息不重試。以和容器相同的方式把攔截器套在監聽方法上（recoverer 取第二個參數為訊息）。
 */
class ConsumerRetryTest {

    /** 對應容器內部呼叫監聽器的介面形狀：攔截器的 recoverer 以第二個參數為 Message。 */
    interface Delegate {
        void invokeListener(Object channel, Message message) throws Exception;
    }

    private final Message message = new Message("body".getBytes(), new MessageProperties());
    private final List<Throwable> recovered = new ArrayList<>();
    private final AtomicInteger attempts = new AtomicInteger();

    private Delegate proxyFailing(int failuresBeforeSuccess, Throwable failure) {
        Delegate target = (channel, msg) -> {
            if (attempts.incrementAndGet() <= failuresBeforeSuccess) {
                throw new ListenerExecutionFailedException("listener failed", failure, msg);
            }
        };
        MessageRecoverer recoverer = (msg, cause) -> recovered.add(cause);
        MethodInterceptor interceptor = ConsumerRetry.interceptor(recoverer);
        ProxyFactory factory = new ProxyFactory(target);
        factory.addAdvice(interceptor);
        return (Delegate) factory.getProxy();
    }

    @Test
    void retryPolicy_isThreeRetriesWithOneTwoFourSeconds() {
        assertThat(ConsumerRetry.MAX_RETRIES).isEqualTo(3);
        assertThat(ConsumerRetry.INITIAL_INTERVAL_MS).isEqualTo(1_000);
        assertThat(ConsumerRetry.MULTIPLIER).isEqualTo(2.0);
        assertThat(ConsumerRetry.MAX_INTERVAL_MS).isEqualTo(4_000);
    }

    /** 嵌入或向量庫的暫時失敗：重試 3 次（總共 4 次處理）後交給 recoverer。 */
    @Test
    void transientFailure_isRetriedThreeTimes_thenRecovered() throws Exception {
        Delegate delegate = proxyFailing(Integer.MAX_VALUE, new CannotCreateTransactionException("down"));

        delegate.invokeListener(null, message);

        assertThat(attempts).hasValue(4);
        assertThat(recovered).singleElement().isInstanceOf(ListenerExecutionFailedException.class);
    }

    @Test
    void failureThenSuccess_isNotRecovered() throws Exception {
        Delegate delegate = proxyFailing(1, new IllegalStateException("temporary"));

        delegate.invokeListener(null, message);

        assertThat(attempts).hasValue(2);
        assertThat(recovered).isEmpty();
    }

    /** 毒訊息（PoisonMessageException）第一次失敗就交給 recoverer，不重試。 */
    @Test
    void poisonMessage_isNotRetried_andRecoveredImmediately() throws Exception {
        Delegate delegate = proxyFailing(Integer.MAX_VALUE, new PoisonMessageException("訊息不是合法的 JSON"));

        delegate.invokeListener(null, message);

        assertThat(attempts).hasValue(1);
        assertThat(recovered).hasSize(1);
    }
}

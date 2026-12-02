package com.smartticket.notification.messaging;

import com.smartticket.notification.config.RetryProperties;
import com.smartticket.notification.service.PoisonMessageException;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.retry.policy.SimpleRetryPolicy;

import java.util.Map;

/** 組出消費端的重試攔截器：本地重試（間隔遞增），用完或遇到毒訊息時交給 recoverer。 */
public final class ConsumerRetry {

    private ConsumerRetry() {
    }

    /**
     * 第一次處理失敗後最多再重試 {@code maxRetries} 次（總共 {@code maxRetries + 1} 次處理）。
     * {@link PoisonMessageException}（含被框架包在內層的情況）不重試，第一次失敗就交給 recoverer。
     */
    public static MethodInterceptor interceptor(RetryProperties properties, MessageRecoverer recoverer) {
        SimpleRetryPolicy policy = new SimpleRetryPolicy(
                properties.getMaxRetries() + 1,
                Map.of(PoisonMessageException.class, false),
                true,   // 沿著 cause 找：框架會把例外包在 ListenerExecutionFailedException 裡
                true);  // 其他例外都重試
        return RetryInterceptorBuilder.stateless()
                .retryPolicy(policy)
                .backOffOptions(properties.getInitialInterval().toMillis(), properties.getMultiplier(),
                        properties.getMaxInterval().toMillis())
                .recoverer(recoverer)
                .build();
    }
}

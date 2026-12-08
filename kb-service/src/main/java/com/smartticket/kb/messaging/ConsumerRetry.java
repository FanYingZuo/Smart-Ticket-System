package com.smartticket.kb.messaging;

import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.retry.policy.SimpleRetryPolicy;

import java.util.Map;

/**
 * 消費端的重試攔截器（architecture.md 5.1、第 7 節）：第一次失敗後最多再重試 3 次，間隔 1s、2s、4s，
 * 仍失敗交給 recoverer（進死信佇列）。毒訊息不重試，第一次失敗就交給 recoverer。
 * 次數與間隔寫死，不開放設定（2026-12-09 定案）。
 */
public final class ConsumerRetry {

    /** 第一次失敗後最多再重試的次數 */
    public static final int MAX_RETRIES = 3;
    static final long INITIAL_INTERVAL_MS = 1_000;
    static final double MULTIPLIER = 2.0;
    /** 1s、2s、4s：第三次等待即達上限 */
    static final long MAX_INTERVAL_MS = 4_000;

    private ConsumerRetry() {
    }

    public static MethodInterceptor interceptor(MessageRecoverer recoverer) {
        SimpleRetryPolicy policy = new SimpleRetryPolicy(
                MAX_RETRIES + 1,
                Map.of(PoisonMessageException.class, false),
                true,   // 沿著 cause 找：框架會把例外包在 ListenerExecutionFailedException 裡
                true);  // 其他例外都重試
        return RetryInterceptorBuilder.stateless()
                .retryPolicy(policy)
                .backOffOptions(INITIAL_INTERVAL_MS, MULTIPLIER, MAX_INTERVAL_MS)
                .recoverer(recoverer)
                .build();
    }
}

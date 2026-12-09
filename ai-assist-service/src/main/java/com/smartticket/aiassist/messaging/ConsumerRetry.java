package com.smartticket.aiassist.messaging;

import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.retry.backoff.ExponentialBackOffPolicy;
import org.springframework.retry.backoff.Sleeper;
import org.springframework.retry.policy.SimpleRetryPolicy;

import java.util.Map;

/**
 * 消費端的重試攔截器（architecture.md 5.2、第 7 節）：第一次失敗後最多再重試 3 次，間隔 1s、2s、4s，
 * 仍失敗交給 recoverer（進死信佇列）。毒訊息不重試，第一次失敗就交給 recoverer。
 * 次數與間隔寫死，不開放設定（比照 kb-service，2026-12-09 定案）。
 */
public final class ConsumerRetry {

    /** 第一次失敗後最多再重試的次數 */
    public static final int MAX_RETRIES = 3;
    public static final long INITIAL_INTERVAL_MS = 1_000;
    public static final double MULTIPLIER = 2.0;
    /** 1s、2s、4s：第三次等待即達上限 */
    public static final long MAX_INTERVAL_MS = 4_000;

    private ConsumerRetry() {
    }

    public static MethodInterceptor interceptor(MessageRecoverer recoverer) {
        return interceptor(recoverer, null);
    }

    /**
     * 供測試注入 {@link Sleeper}：記錄實際的等待時間而不真的等待，讓重試測試不必睡上 7 秒。
     *
     * @param sleeper 等待的實作；null 表示使用預設（真的等待）
     */
    public static MethodInterceptor interceptor(MessageRecoverer recoverer, Sleeper sleeper) {
        SimpleRetryPolicy policy = new SimpleRetryPolicy(
                MAX_RETRIES + 1,
                Map.of(PoisonMessageException.class, false),
                true,   // 沿著 cause 找：框架會把例外包在 ListenerExecutionFailedException 裡
                true);  // 其他例外都重試
        ExponentialBackOffPolicy backOff = new ExponentialBackOffPolicy();
        backOff.setInitialInterval(INITIAL_INTERVAL_MS);
        backOff.setMultiplier(MULTIPLIER);
        backOff.setMaxInterval(MAX_INTERVAL_MS);
        if (sleeper != null) {
            backOff.setSleeper(sleeper);
        }
        return RetryInterceptorBuilder.stateless()
                .retryPolicy(policy)
                .backOffPolicy(backOff)
                .recoverer(recoverer)
                .build();
    }
}

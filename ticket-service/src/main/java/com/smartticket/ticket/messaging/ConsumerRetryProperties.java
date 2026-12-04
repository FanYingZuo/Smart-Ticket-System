package com.smartticket.ticket.messaging;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 消費失敗的本地重試設定（{@code ticket.consumer.retry.*}），比照 notification-service（architecture.md 第 7 節）。
 * 預設：失敗後再重試 3 次，間隔 1s、2s、4s（總共最多處理 4 次），之後進死信佇列。
 */
@ConfigurationProperties(prefix = "ticket.consumer.retry")
public class ConsumerRetryProperties implements InitializingBean {

    /** 第一次失敗後最多再重試幾次 */
    private int maxRetries = 3;
    /** 第一次重試前的等待時間 */
    private Duration initialInterval = Duration.ofSeconds(1);
    /** 每次重試的間隔倍數 */
    private double multiplier = 2.0;
    /** 單次等待時間的上限 */
    private Duration maxInterval = Duration.ofSeconds(10);

    /**
     * 啟動時驗證設定，不合法就讓服務啟動失敗（不引入額外的驗證套件）。
     * 條件：maxRetries >= 0、multiplier >= 1、兩個間隔皆 > 0、maxInterval >= initialInterval。
     */
    @Override
    public void afterPropertiesSet() {
        validate();
    }

    void validate() {
        if (maxRetries < 0) {
            throw new IllegalStateException("ticket.consumer.retry.max-retries 不可小於 0");
        }
        if (Double.isNaN(multiplier) || multiplier < 1.0) {
            throw new IllegalStateException("ticket.consumer.retry.multiplier 不可小於 1");
        }
        if (initialInterval == null || initialInterval.isNegative() || initialInterval.isZero()) {
            throw new IllegalStateException("ticket.consumer.retry.initial-interval 必須大於 0");
        }
        if (maxInterval == null || maxInterval.isNegative() || maxInterval.isZero()) {
            throw new IllegalStateException("ticket.consumer.retry.max-interval 必須大於 0");
        }
        if (maxInterval.compareTo(initialInterval) < 0) {
            throw new IllegalStateException("ticket.consumer.retry.max-interval 不可小於 initial-interval");
        }
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }

    public Duration getInitialInterval() {
        return initialInterval;
    }

    public void setInitialInterval(Duration initialInterval) {
        this.initialInterval = initialInterval;
    }

    public double getMultiplier() {
        return multiplier;
    }

    public void setMultiplier(double multiplier) {
        this.multiplier = multiplier;
    }

    public Duration getMaxInterval() {
        return maxInterval;
    }

    public void setMaxInterval(Duration maxInterval) {
        this.maxInterval = maxInterval;
    }
}

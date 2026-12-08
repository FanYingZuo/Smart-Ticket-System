package com.smartticket.dashboard.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 重試設定的啟動驗證：不合法的設定讓服務啟動失敗。 */
class RetryPropertiesTest {

    @Test
    void defaultsAreValid() {
        RetryProperties properties = new RetryProperties();

        properties.validate();

        assertThat(properties.getMaxRetries()).isEqualTo(3);
    }

    @Test
    void rejectsNegativeMaxRetries() {
        RetryProperties properties = new RetryProperties();
        properties.setMaxRetries(-1);

        assertThatThrownBy(properties::validate).hasMessageContaining("max-retries");
    }

    @Test
    void rejectsMultiplierBelowOne() {
        RetryProperties properties = new RetryProperties();
        properties.setMultiplier(0.5);

        assertThatThrownBy(properties::validate).hasMessageContaining("multiplier");
    }

    @Test
    void rejectsNaNMultiplier() {
        RetryProperties properties = new RetryProperties();
        properties.setMultiplier(Double.NaN);

        assertThatThrownBy(properties::validate).hasMessageContaining("multiplier");
    }

    @Test
    void rejectsZeroOrMissingInitialInterval() {
        RetryProperties zero = new RetryProperties();
        zero.setInitialInterval(Duration.ZERO);
        RetryProperties missing = new RetryProperties();
        missing.setInitialInterval(null);

        assertThatThrownBy(zero::validate).hasMessageContaining("initial-interval");
        assertThatThrownBy(missing::validate).hasMessageContaining("initial-interval");
    }

    @Test
    void rejectsMaxIntervalBelowInitialInterval() {
        RetryProperties properties = new RetryProperties();
        properties.setMaxInterval(Duration.ofMillis(10));

        assertThatThrownBy(properties::validate).hasMessageContaining("max-interval");
    }

    @Test
    void afterPropertiesSetValidates() {
        RetryProperties properties = new RetryProperties();
        properties.setMaxRetries(-1);

        assertThatThrownBy(properties::afterPropertiesSet).isInstanceOf(IllegalStateException.class);
    }
}

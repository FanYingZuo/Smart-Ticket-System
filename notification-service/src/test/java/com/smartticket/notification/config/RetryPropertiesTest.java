package com.smartticket.notification.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/** 非法的重試設定讓服務啟動失敗。 */
class RetryPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class);

    @EnableConfigurationProperties(RetryProperties.class)
    static class Config {
    }

    @Test
    void defaults_areValid() {
        runner.run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void validCustomValues_areAccepted() {
        runner.withPropertyValues("notification.retry.max-retries=0", "notification.retry.multiplier=1",
                        "notification.retry.initial-interval=1ms", "notification.retry.max-interval=1ms")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "notification.retry.max-retries=-1",
            "notification.retry.multiplier=0.5",
            "notification.retry.multiplier=0",
            "notification.retry.initial-interval=0s",
            "notification.retry.initial-interval=-1s",
            "notification.retry.max-interval=0s",
            "notification.retry.max-interval=1ms"
    })
    void invalidValues_failStartup(String property) {
        // 最後一項：max-interval 小於預設的 initial-interval（1s）
        runner.withPropertyValues(property).run(context -> assertThat(context).hasFailed());
    }
}

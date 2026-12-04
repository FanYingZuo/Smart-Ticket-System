package com.smartticket.ticket.messaging;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** 非法的重試設定讓服務啟動失敗（比照 notification-service）。 */
class ConsumerRetryPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class);

    @EnableConfigurationProperties(ConsumerRetryProperties.class)
    static class Config {
    }

    @Test
    void defaults_areValid() {
        runner.run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void validCustomValues_areBound() {
        runner.withPropertyValues("ticket.consumer.retry.max-retries=0", "ticket.consumer.retry.multiplier=1",
                        "ticket.consumer.retry.initial-interval=1ms", "ticket.consumer.retry.max-interval=1ms")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ConsumerRetryProperties properties = context.getBean(ConsumerRetryProperties.class);
                    assertThat(properties.getMaxRetries()).isZero();
                    assertThat(properties.getMultiplier()).isEqualTo(1.0);
                    assertThat(properties.getInitialInterval()).isEqualTo(Duration.ofMillis(1));
                    assertThat(properties.getMaxInterval()).isEqualTo(Duration.ofMillis(1));
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ticket.consumer.retry.max-retries=-1",
            "ticket.consumer.retry.multiplier=0.5",
            "ticket.consumer.retry.multiplier=0",
            "ticket.consumer.retry.multiplier=NaN",
            "ticket.consumer.retry.initial-interval=0s",
            "ticket.consumer.retry.initial-interval=-1s",
            "ticket.consumer.retry.max-interval=0s",
            "ticket.consumer.retry.max-interval=1ms"
    })
    void invalidValues_failStartup(String property) {
        // 最後一項：max-interval 小於預設的 initial-interval（1s）
        runner.withPropertyValues(property).run(context -> assertThat(context).hasFailed());
    }
}

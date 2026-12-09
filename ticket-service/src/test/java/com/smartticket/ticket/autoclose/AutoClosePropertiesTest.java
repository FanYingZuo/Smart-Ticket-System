package com.smartticket.ticket.autoclose;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** {@code ticket.auto-close.interval}：預設 10 分鐘，接受 ISO-8601 與簡寫，不得為 0 或負值（否則啟動失敗）。 */
class AutoClosePropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class);

    @EnableConfigurationProperties(AutoCloseProperties.class)
    static class Config {
    }

    @Test
    void defaultInterval_isTenMinutes() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(AutoCloseProperties.class).interval()).isEqualTo(Duration.ofMinutes(10));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT5M", "5m", "300s", "300000ms"})
    void isoAndShorthandValues_areBound(String value) {
        runner.withPropertyValues("ticket.auto-close.interval=" + value).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(AutoCloseProperties.class).interval()).isEqualTo(Duration.ofMinutes(5));
        });
    }

    @Test
    void subSecondInterval_isAllowed() {
        runner.withPropertyValues("ticket.auto-close.interval=PT0.05S").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(AutoCloseProperties.class).interval()).isEqualTo(Duration.ofMillis(50));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"0s", "PT0S", "-1m", "PT-10M", "0"})
    void zeroOrNegativeInterval_failsStartupWithClearMessage(String value) {
        runner.withPropertyValues("ticket.auto-close.interval=" + value).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("ticket.auto-close.interval 必須大於 0");
        });
    }

    @Test
    void unparsableInterval_failsStartup() {
        runner.withPropertyValues("ticket.auto-close.interval=很久").run(context -> assertThat(context).hasFailed());
    }
}

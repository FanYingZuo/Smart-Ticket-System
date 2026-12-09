package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/** {@code ai.jev.ask-timeout}（問答把關的 Jev 逾時，architecture.md 5.4）：預設 5 秒、設定綁定、0 或負值啟動即失敗。 */
class JevAskTimeoutPropertiesTest {

    @Configuration
    @EnableConfigurationProperties(JevProperties.class)
    static class PropertiesConfig {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Test
    void default_isFiveSeconds_andBTimeoutIsUnchanged() {
        JevProperties properties = new JevProperties(null, null, null, null, null);

        assertThat(properties.askTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(properties.threshold()).isEqualTo(0.7);
    }

    /** (b) 既有的五參數寫法保留：問答逾時取預設，其餘照舊。 */
    @Test
    void fiveArgumentConstructor_keepsDefaultAskTimeout() {
        JevProperties properties = new JevProperties("k", "http://localhost/x", Duration.ofSeconds(3), 0.8, "m");

        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(3));
        assertThat(properties.askTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(properties.threshold()).isEqualTo(0.8);
        assertThat(properties.model()).isEqualTo("m");
    }

    @Test
    void binder_mapsAskTimeoutKey_independentlyOfTimeout() {
        Map<String, String> source = Map.of("ai.jev.ask-timeout", "2500ms", "ai.jev.timeout", "7s");

        JevProperties properties = new Binder(new MapConfigurationPropertySource(source))
                .bind("ai.jev", JevProperties.class).get();

        assertThat(properties.askTimeout()).isEqualTo(Duration.ofMillis(2500));
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(7));
    }

    /** 設定檔（application.yml）寫的預設值：ask-timeout 為 5 秒，其他 ai.jev.* 沒有被改動。 */
    @Test
    void applicationYml_defaults() throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"));

        JevProperties properties = new Binder(ConfigurationPropertySources.from(sources))
                .bind("ai.jev", JevProperties.class).get();

        assertThat(properties.askTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(properties.threshold()).isEqualTo(0.7);
        assertThat(properties.url()).isEqualTo("https://api.typesafe.ai/v1/systemone");
        assertThat(properties.model()).isEqualTo("jev-latest");
    }

    @Test
    void springContext_bindsAskTimeoutFromProperties() {
        runner.withPropertyValues("ai.jev.ask-timeout=3s").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(JevProperties.class).askTimeout()).isEqualTo(Duration.ofSeconds(3));
        });
    }

    @Test
    void zeroOrNegative_isRejectedByConstructor() {
        assertThatThrownBy(() -> new JevProperties("k", null, null, Duration.ZERO, 0.7, null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ai.jev.ask-timeout");
        assertThatThrownBy(() -> new JevProperties("k", null, null, Duration.ofSeconds(-1), 0.7, null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ai.jev.ask-timeout");
    }

    @Test
    void zeroOrNegativeAskTimeout_failsStartup() {
        for (String invalid : List.of("0s", "0", "-1s", "-500ms")) {
            runner.withPropertyValues("ai.jev.ask-timeout=" + invalid).run(context -> {
                assertThat(context).hasFailed();
                Throwable root = NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure());
                assertThat(root).isInstanceOf(IllegalStateException.class);
                assertThat(root.getMessage()).contains("ai.jev.ask-timeout");
            });
        }
    }

    @Test
    void toString_showsAskTimeoutButNeverTheKey() {
        JevProperties properties = new JevProperties("test-fake-key", null, null, Duration.ofSeconds(4), null, null);

        assertThat(properties.toString()).contains("askTimeout=PT4S").doesNotContain("test-fake-key");
    }
}

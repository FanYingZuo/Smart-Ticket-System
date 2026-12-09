package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** Jev 設定的預設值與驗證（architecture.md 5.2）：金鑰不出現在 toString。 */
class JevPropertiesTest {

    @Test
    void defaults_matchArchitecture() {
        JevProperties properties = new JevProperties(null, null, null, null, null);

        assertThat(properties.url()).isEqualTo("https://api.typesafe.ai/v1/systemone");
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(properties.threshold()).isEqualTo(0.7);
        assertThat(properties.model()).isEqualTo("jev-latest");
        assertThat(properties.apiKeyConfigured()).isFalse();
    }

    @Test
    void blankKey_isNotConfigured_andNonBlankIs() {
        assertThat(new JevProperties("  ", null, null, null, null).apiKeyConfigured()).isFalse();
        assertThat(new JevProperties("test-fake-key", null, null, null, null).apiKeyConfigured()).isTrue();
    }

    /** 金鑰前後的空白與換行會被去掉（環境變數常夾帶結尾換行，放進 header 會被拒絕）。 */
    @Test
    void apiKey_isStripped() {
        JevProperties properties = new JevProperties(" test-fake-key\r\n", null, null, null, null);

        assertThat(properties.apiKey()).isEqualTo("test-fake-key");
        assertThat(properties.apiKeyConfigured()).isTrue();
    }

    @Test
    void toString_neverContainsKey() {
        JevProperties properties = new JevProperties("test-fake-key", null, null, null, null);

        assertThat(properties.toString()).doesNotContain("test-fake-key").contains("apiKeyConfigured=true");
    }

    /** 設定鍵 ai.jev.* 綁到各欄位：金鑰、網址、逾時、門檻、模型名稱。 */
    @Test
    void binder_mapsAiJevKeysToFields() {
        Map<String, String> source = Map.of(
                "ai.jev.api-key", "test-fake-key",
                "ai.jev.url", "http://127.0.0.1:9/v1/systemone",
                "ai.jev.timeout", "3s",
                "ai.jev.threshold", "0.85",
                "ai.jev.model", "jev-test");

        JevProperties properties = new Binder(new MapConfigurationPropertySource(source))
                .bind("ai.jev", JevProperties.class).get();

        assertThat(properties.apiKeyConfigured()).isTrue();
        assertThat(properties.url()).isEqualTo("http://127.0.0.1:9/v1/systemone");
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(3));
        assertThat(properties.threshold()).isEqualTo(0.85);
        assertThat(properties.model()).isEqualTo("jev-test");
        assertThat(properties.toString()).doesNotContain("test-fake-key");
    }

    /** 環境變數 JEV_API_KEY 未設定時 application.yml 的 ${JEV_API_KEY:} 解析為空字串：視為未設定。 */
    @Test
    void binder_emptyApiKey_isNotConfigured() {
        JevProperties properties = new Binder(new MapConfigurationPropertySource(Map.of("ai.jev.api-key", "")))
                .bind("ai.jev", JevProperties.class).get();

        assertThat(properties.apiKeyConfigured()).isFalse();
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void invalidTimeoutOrThreshold_isRejected() {
        assertThatThrownBy(() -> new JevProperties("k", null, Duration.ZERO, null, null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JevProperties("k", null, null, 1.5, null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JevProperties("k", null, null, -0.1, null))
                .isInstanceOf(IllegalStateException.class);
    }
}

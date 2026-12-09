package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartticket.aiassist.security.TestTokens;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 設定檔的 Jev 段落與 RabbitMQ 連線設定能綁定到程式（architecture.md 5.2）。
 * 金鑰覆寫為空字串，避免開發者的環境變數 JEV_API_KEY 影響測試。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "ai.jev.api-key=")
class JevSettingsBindingTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    @Autowired
    private JevProperties properties;

    @Test
    void yamlDefaults_areBound() {
        assertThat(properties.threshold()).isEqualTo(0.7);
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(properties.url()).isEqualTo("https://api.typesafe.ai/v1/systemone");
        assertThat(properties.model()).isEqualTo("jev-latest");
        assertThat(properties.apiKeyConfigured()).isFalse();
    }
}

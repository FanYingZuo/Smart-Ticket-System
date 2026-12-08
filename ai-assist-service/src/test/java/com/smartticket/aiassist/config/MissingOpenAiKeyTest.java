package com.smartticket.aiassist.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartticket.aiassist.AiAssistServiceApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

/** 沒有金鑰時服務仍可啟動（architecture.md 5.1、10）；不呼叫模型。 */
class MissingOpenAiKeyTest {

    /** docker-compose 對沒填的選填變數傳入空字串。命令列參數優先於環境變數，不受開發者本機設定影響。 */
    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void blankVariables_usePlaceholderAndDefaultModel(String value) {
        try (ConfigurableApplicationContext context =
                     start("--OPENAI_API_KEY=" + value, "--OPENAI_CHAT_MODEL=" + value)) {
            assertDefaults(context.getEnvironment());
        }
    }

    @Test
    @DisabledIfEnvironmentVariable(named = "OPENAI_API_KEY", matches = "(?s).*")
    @DisabledIfEnvironmentVariable(named = "OPENAI_CHAT_MODEL", matches = "(?s).*")
    void unsetVariables_usePlaceholderAndDefaultModel() {
        try (ConfigurableApplicationContext context = start()) {
            assertDefaults(context.getEnvironment());
        }
    }

    @Test
    void configuredValues_areKept() {
        try (ConfigurableApplicationContext context =
                     start("--OPENAI_API_KEY=test-fake-key", "--OPENAI_CHAT_MODEL=test-model")) {
            Environment environment = context.getEnvironment();
            assertThat(environment.getProperty("spring.ai.openai.api-key")).isEqualTo("test-fake-key");
            assertThat(environment.getProperty("spring.ai.openai.chat.options.model")).isEqualTo("test-model");
        }
    }

    private static void assertDefaults(Environment environment) {
        assertThat(environment.getProperty("spring.ai.openai.api-key")).isEqualTo("not-configured");
        assertThat(environment.getProperty("spring.ai.openai.chat.options.model")).isEqualTo("gpt-4o-mini");
    }

    private static ConfigurableApplicationContext start(String... args) {
        return new SpringApplicationBuilder(AiAssistServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run(args);
    }
}

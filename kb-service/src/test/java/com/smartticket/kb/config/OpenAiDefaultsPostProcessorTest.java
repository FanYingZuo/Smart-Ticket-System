package com.smartticket.kb.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

/** 金鑰為空白時改用佔位值，未設定金鑰時服務仍可啟動（architecture.md 5.1、10）。 */
class OpenAiDefaultsPostProcessorTest {

    private static final String KEY = "spring.ai.openai.api-key";

    @Test
    void blankKeyFallsBackToPlaceholder() {
        MockEnvironment environment = new MockEnvironment().withProperty(KEY, "");

        new OpenAiDefaultsPostProcessor().postProcessEnvironment(environment, null);

        assertThat(environment.getProperty(KEY)).isEqualTo("not-configured");
    }

    @Test
    void missingKeyFallsBackToPlaceholder() {
        MockEnvironment environment = new MockEnvironment();

        new OpenAiDefaultsPostProcessor().postProcessEnvironment(environment, null);

        assertThat(environment.getProperty(KEY)).isEqualTo("not-configured");
    }

    @Test
    void configuredKeyIsKept() {
        MockEnvironment environment = new MockEnvironment().withProperty(KEY, "configured-value");

        new OpenAiDefaultsPostProcessor().postProcessEnvironment(environment, null);

        assertThat(environment.getProperty(KEY)).isEqualTo("configured-value");
    }
}

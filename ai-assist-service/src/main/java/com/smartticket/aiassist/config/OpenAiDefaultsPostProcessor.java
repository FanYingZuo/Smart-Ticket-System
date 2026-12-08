package com.smartticket.aiassist.config;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.StringUtils;

/**
 * 金鑰或模型名稱為空白時改用佔位值與預設模型（architecture.md 5.1、10）。
 *
 * <p>設定檔的 {@code ${VAR:default}} 只在變數未設定時套用預設值；docker-compose 對沒填的選填變數
 * 傳入的是空字串，而 Spring AI 要求 api-key 非空，服務會啟動失敗。
 * 需在設定檔載入之後執行，登記於 {@code META-INF/spring.factories}。
 */
public class OpenAiDefaultsPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String API_KEY_PROPERTY = "spring.ai.openai.api-key";
    static final String MODEL_PROPERTY = "spring.ai.openai.chat.options.model";
    static final String PLACEHOLDER_API_KEY = "not-configured";
    static final String DEFAULT_MODEL = "gpt-4o-mini";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> defaults = new LinkedHashMap<>();
        if (!StringUtils.hasText(environment.getProperty(API_KEY_PROPERTY))) {
            defaults.put(API_KEY_PROPERTY, PLACEHOLDER_API_KEY);
        }
        if (!StringUtils.hasText(environment.getProperty(MODEL_PROPERTY))) {
            defaults.put(MODEL_PROPERTY, DEFAULT_MODEL);
        }
        if (!defaults.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource("openAiBlankDefaults", defaults));
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}

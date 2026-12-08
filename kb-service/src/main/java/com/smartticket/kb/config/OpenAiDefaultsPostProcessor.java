package com.smartticket.kb.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.StringUtils;

import java.util.Map;

/**
 * 金鑰為空白時改用佔位值（architecture.md 5.1、10）。
 *
 * <p>設定檔的 {@code ${VAR:default}} 只在變數未設定時套用預設值；docker-compose 對沒填的選填變數
 * 傳入的是空字串，而 Spring AI 要求 api-key 非空，服務會啟動失敗。未設定金鑰時服務照常啟動，
 * 索引與搜尋呼叫 embedding 時才失敗。需在設定檔載入之後執行，登記於 META-INF/spring.factories。
 */
public class OpenAiDefaultsPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String API_KEY_PROPERTY = "spring.ai.openai.api-key";
    static final String PLACEHOLDER_API_KEY = "not-configured";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!StringUtils.hasText(environment.getProperty(API_KEY_PROPERTY))) {
            environment.getPropertySources().addFirst(
                    new MapPropertySource("openAiBlankDefaults", Map.of(API_KEY_PROPERTY, PLACEHOLDER_API_KEY)));
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}

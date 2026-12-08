package com.smartticket.kb.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;

/**
 * 為 OpenAI embedding 呼叫設定連線與讀取逾時（architecture.md 5.1），做法同 ai-assist-service 的 ModelHttpConfig。
 *
 * <p>Spring AI 的 OpenAI embedding 自動配置會取用 Spring Boot 自動配置的 {@code RestClient.Builder}，
 * 因此這裡的 {@link RestClientCustomizer} 會套用到它。ChromaClient 自行以 {@code RestClient.builder()} 建立，
 * 不受影響，維持原本的設定。
 *
 * <p>使用 {@link SimpleClientHttpRequestFactory}：它的讀取逾時涵蓋回應內容。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EmbeddingHttpProperties.class)
public class EmbeddingHttpConfig {

    @Bean
    RestClientCustomizer embeddingHttpTimeoutCustomizer(EmbeddingHttpProperties properties) {
        return builder -> {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(properties.connectTimeout());
            factory.setReadTimeout(properties.readTimeout());
            builder.requestFactory(factory);
        };
    }
}

package com.smartticket.aiassist.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;

/**
 * 為模型呼叫設定連線與讀取逾時（architecture.md 5.1），並記下回應狀態碼供失敗紀錄使用（4.2）。
 *
 * <p>套用在 Spring Boot 自動配置的 {@code RestClient.Builder}，本服務只有 Spring AI 的 OpenAI 模型使用它。
 * 呼叫 ticket-service（自行以 {@code RestClient.builder()} 建立）與取得 JWKS（自行建立 RestTemplate）不受影響；
 * 日後若有其他元件改用自動配置的 builder，會一併套到這裡的逾時，需另行設定。
 *
 * <p>使用 {@link SimpleClientHttpRequestFactory}：它的讀取逾時涵蓋回應內容；
 * JDK HttpClient 版本只限制到收到回應 header 為止，回應內容中途停住時執行緒會一直卡住。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ModelHttpProperties.class)
public class ModelHttpConfig {

    @Bean
    RestClientCustomizer modelHttpTimeoutCustomizer(ModelHttpProperties properties) {
        return builder -> {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(properties.connectTimeout());
            factory.setReadTimeout(properties.readTimeout());
            builder.requestFactory(factory);
            builder.requestInterceptor(ModelCallDiagnostics.interceptor());
        };
    }
}

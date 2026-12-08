package com.smartticket.kb.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * OpenAI embedding 呼叫的連線與讀取逾時（architecture.md 5.1），與 ai-assist-service 的 {@code ai.model-http} 相同做法。
 * 實際值放在 config/application.yml；此處的預設值與之一致。
 */
@ConfigurationProperties(prefix = "kb.embedding-http")
public record EmbeddingHttpProperties(Duration connectTimeout, Duration readTimeout) {

    public EmbeddingHttpProperties {
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(5) : connectTimeout;
        readTimeout = readTimeout == null ? Duration.ofSeconds(20) : readTimeout;
    }
}

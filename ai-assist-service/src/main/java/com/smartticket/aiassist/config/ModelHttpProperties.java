package com.smartticket.aiassist.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 模型 HTTP 呼叫的逾時（architecture.md 5.1）。 */
@ConfigurationProperties(prefix = "ai.model-http")
public record ModelHttpProperties(Duration connectTimeout, Duration readTimeout) {

    public ModelHttpProperties {
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(5) : connectTimeout;
        readTimeout = readTimeout == null ? Duration.ofSeconds(20) : readTimeout;
    }
}

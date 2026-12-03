package com.smartticket.aiassist.assistant;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 對話式操作設定。可轉派的組別沿用 {@code ai.triage.teams} 白名單。 */
@ConfigurationProperties(prefix = "ai.assistant")
public record AssistantProperties(Duration timeout, String ticketServiceUrl, Duration ticketServiceTimeout) {

    public AssistantProperties {
        timeout = timeout == null ? Duration.ofSeconds(20) : timeout;
        ticketServiceUrl = ticketServiceUrl == null ? "http://localhost:8081" : ticketServiceUrl;
        ticketServiceTimeout = ticketServiceTimeout == null ? Duration.ofSeconds(5) : ticketServiceTimeout;
    }
}

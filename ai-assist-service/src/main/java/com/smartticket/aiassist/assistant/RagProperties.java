package com.smartticket.aiassist.assistant;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** RAG 問答設定（architecture.md 5.1「RAG 問答」、9.4）。 */
@ConfigurationProperties(prefix = "ai.rag")
public record RagProperties(
        Integer topK,
        Double similarityThreshold,
        Duration timeout,
        String kbServiceUrl,
        Duration kbServiceTimeout,
        String noAnswerMessage) {

    public RagProperties {
        topK = topK == null ? 4 : topK;
        similarityThreshold = similarityThreshold == null ? 0.4 : similarityThreshold;
        timeout = timeout == null ? Duration.ofSeconds(20) : timeout;
        kbServiceUrl = kbServiceUrl == null ? "http://localhost:8082" : kbServiceUrl;
        kbServiceTimeout = kbServiceTimeout == null ? Duration.ofSeconds(5) : kbServiceTimeout;
        noAnswerMessage = noAnswerMessage == null
                ? "知識庫中找不到相關內容，建議建立工單由工程師協助。" : noAnswerMessage;
    }
}

package com.smartticket.aiassist.jev;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Jev 設定（architecture.md 5.2）。金鑰只來自環境變數 {@code JEV_API_KEY}（設定檔以 {@code ${JEV_API_KEY:}} 讀入），
 * 未設定時為空字串，不呼叫 Jev。{@link #toString()} 刻意不輸出金鑰。
 *
 * @param threshold noul 判定門檻（機率 ≥ 門檻為 true）
 */
@ConfigurationProperties(prefix = "ai.jev")
public record JevProperties(String apiKey, String url, Duration timeout, Double threshold, String model) {

    static final String DEFAULT_URL = "https://api.typesafe.ai/v1/systemone";
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
    static final double DEFAULT_THRESHOLD = 0.7;
    static final String DEFAULT_MODEL = "jev-latest";

    public JevProperties {
        // 去掉前後空白與換行：環境變數常夾帶結尾換行，放進 Authorization header 會被拒絕而難以察覺
        apiKey = apiKey == null ? "" : apiKey.strip();
        url = url == null || url.isBlank() ? DEFAULT_URL : url;
        timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
        threshold = threshold == null ? DEFAULT_THRESHOLD : threshold;
        model = model == null || model.isBlank() ? DEFAULT_MODEL : model;
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalStateException("ai.jev.timeout 必須大於 0");
        }
        if (threshold.isNaN() || threshold < 0 || threshold > 1) {
            throw new IllegalStateException("ai.jev.threshold 必須介於 0 與 1 之間");
        }
    }

    /** 金鑰為空白時視為未設定，不呼叫 Jev。 */
    public boolean apiKeyConfigured() {
        return !apiKey.isBlank();
    }

    @Override
    public String toString() {
        return "JevProperties[url=" + url + ", timeout=" + timeout + ", threshold=" + threshold
                + ", model=" + model + ", apiKeyConfigured=" + apiKeyConfigured() + "]";
    }
}

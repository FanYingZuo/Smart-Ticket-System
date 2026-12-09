package com.smartticket.aiassist.jev;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * Jev 設定（architecture.md 5.2、5.4）。金鑰只來自環境變數 {@code JEV_API_KEY}（設定檔以 {@code ${JEV_API_KEY:}} 讀入），
 * 未設定時為空字串，不呼叫 Jev。{@link #toString()} 刻意不輸出金鑰。
 *
 * @param timeout    Jev (b) 例外標記與打分的呼叫逾時，預設 10 秒
 * @param askTimeout Jev (c) 問答把關的呼叫逾時（{@code ai.jev.ask-timeout}），預設 5 秒。
 *                   問答是使用者等待回覆的同步請求，因此比 (b) 短（architecture.md 5.4）
 * @param threshold  noul 判定門檻（機率 ≥ 門檻為 true）；(b) 與問答把關共用
 */
@ConfigurationProperties(prefix = "ai.jev")
public record JevProperties(String apiKey, String url, Duration timeout, Duration askTimeout, Double threshold,
                            String model) {

    static final String DEFAULT_URL = "https://api.typesafe.ai/v1/systemone";
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
    static final Duration DEFAULT_ASK_TIMEOUT = Duration.ofSeconds(5);
    static final double DEFAULT_THRESHOLD = 0.7;
    static final String DEFAULT_MODEL = "jev-latest";

    // 有兩個建構子時，Spring Boot 須明確指定綁定用的那一個
    @ConstructorBinding
    public JevProperties {
        // 去掉前後空白與換行：環境變數常夾帶結尾換行，放進 Authorization header 會被拒絕而難以察覺
        apiKey = apiKey == null ? "" : apiKey.strip();
        url = url == null || url.isBlank() ? DEFAULT_URL : url;
        timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
        askTimeout = askTimeout == null ? DEFAULT_ASK_TIMEOUT : askTimeout;
        threshold = threshold == null ? DEFAULT_THRESHOLD : threshold;
        model = model == null || model.isBlank() ? DEFAULT_MODEL : model;
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalStateException("ai.jev.timeout 必須大於 0");
        }
        if (askTimeout.isNegative() || askTimeout.isZero()) {
            throw new IllegalStateException("ai.jev.ask-timeout 必須大於 0");
        }
        if (threshold.isNaN() || threshold < 0 || threshold > 1) {
            throw new IllegalStateException("ai.jev.threshold 必須介於 0 與 1 之間");
        }
    }

    /** (b) 既有的五參數寫法：問答逾時取預設值（5 秒）。 */
    public JevProperties(String apiKey, String url, Duration timeout, Double threshold, String model) {
        this(apiKey, url, timeout, null, threshold, model);
    }

    /** 金鑰為空白時視為未設定，不呼叫 Jev。 */
    public boolean apiKeyConfigured() {
        return !apiKey.isBlank();
    }

    @Override
    public String toString() {
        return "JevProperties[url=" + url + ", timeout=" + timeout + ", askTimeout=" + askTimeout
                + ", threshold=" + threshold + ", model=" + model + ", apiKeyConfigured=" + apiKeyConfigured() + "]";
    }
}

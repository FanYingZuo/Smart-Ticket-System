package com.smartticket.aiassist.jev;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;

/**
 * 呼叫 Jev 的 HTTP 客戶端（architecture.md 5.2、5.4）：{@code POST} 到 {@code ai.jev.url}，Bearer 金鑰，不重試。
 * 逾時由呼叫端指定：(b) 用 {@code ai.jev.timeout}（{@link #call(Map)}），問答把關用 {@code ai.jev.ask-timeout}
 * （{@link #call(Map, Duration)}）。指定的逾時同時是連線逾時、單次請求逾時與整體等待上限。
 * 不跟隨 redirect，避免金鑰被帶到別處。失敗一律丟出 {@link JevCallException}，不輸出回應內容或金鑰。
 */
@Component
public class JevClient {

    private final JevProperties properties;
    private final ObjectMapper objectMapper;
    /** JDK HttpClient 的連線逾時是客戶端層級的設定，因此每種逾時值各用一個客戶端（實際只會有兩種）。 */
    private final Map<Duration, HttpClient> httpClients = new ConcurrentHashMap<>();

    public JevClient(JevProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /**
     * 以 {@code ai.jev.timeout} 為逾時（Jev (b)）。
     *
     * @return Jev 回應的原始內容（只交給 {@link JevConverter} 解析）
     * @throws JevCallException 逾時、非 2xx 或連線錯誤
     */
    public byte[] call(Map<String, Object> requestBody) {
        return call(requestBody, properties.timeout());
    }

    /**
     * 以指定的逾時呼叫（問答把關用 {@code ai.jev.ask-timeout}）。逾時值須大於 0，否則視為呼叫錯誤。
     *
     * @return Jev 回應的原始內容（只交給 {@link JevConverter} 解析）
     * @throws JevCallException 逾時、非 2xx 或連線錯誤
     */
    public byte[] call(Map<String, Object> requestBody, Duration timeout) {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new JevCallException(JevFailureType.CALL_ERROR);
        }
        HttpClient httpClient;
        HttpRequest request;
        try {
            httpClient = httpClients.computeIfAbsent(timeout, JevClient::newHttpClient);
            request = HttpRequest.newBuilder(URI.create(properties.url()))
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + properties.apiKey())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(serialize(requestBody)))
                    .build();
        } catch (IllegalArgumentException ex) {
            // 設定的 URL 不合法；例外原文可能含 URL，不帶出
            throw new JevCallException(JevFailureType.CALL_ERROR);
        }
        CompletableFuture<HttpResponse<byte[]>> future =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        HttpResponse<byte[]> response;
        try {
            response = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw new JevCallException(JevFailureType.TIMEOUT);
        } catch (InterruptedException ex) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new JevCallException(JevFailureType.CALL_ERROR);
        } catch (ExecutionException ex) {
            boolean timedOut = ex.getCause() instanceof HttpTimeoutException;
            throw new JevCallException(timedOut ? JevFailureType.TIMEOUT : JevFailureType.CALL_ERROR);
        }
        if (response.statusCode() / 100 != 2) {
            throw new JevCallException(JevFailureType.UPSTREAM_ERROR);
        }
        return response.body();
    }

    private static HttpClient newHttpClient(Duration connectTimeout) {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private byte[] serialize(Map<String, Object> requestBody) {
        try {
            return objectMapper.writeValueAsBytes(requestBody);
        } catch (JsonProcessingException ex) {
            throw new JevCallException(JevFailureType.CALL_ERROR);
        }
    }
}

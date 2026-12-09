package com.smartticket.aiassist.jev;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;

/**
 * 呼叫 Jev 的 HTTP 客戶端（architecture.md 5.2）：{@code POST} 到 {@code ai.jev.url}，Bearer 金鑰，不重試。
 * 整體逾時為 {@code ai.jev.timeout}（連線與回應合計）。不跟隨 redirect，避免金鑰被帶到別處。
 * 失敗一律丟出 {@link JevCallException}，不輸出回應內容或金鑰。
 */
@Component
public class JevClient {

    private final JevProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public JevClient(JevProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.timeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * @return Jev 回應的原始內容（只交給 {@link JevConverter} 解析）
     * @throws JevCallException 逾時、非 2xx 或連線錯誤
     */
    public byte[] call(Map<String, Object> requestBody) {
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(properties.url()))
                    .timeout(properties.timeout())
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
            response = future.get(properties.timeout().toMillis(), TimeUnit.MILLISECONDS);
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

    private byte[] serialize(Map<String, Object> requestBody) {
        try {
            return objectMapper.writeValueAsBytes(requestBody);
        } catch (JsonProcessingException ex) {
            throw new JevCallException(JevFailureType.CALL_ERROR);
        }
    }
}

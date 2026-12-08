package com.smartticket.aiassist.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.web.ApiException;
import com.smartticket.aiassist.web.RequestIdValve;
import java.io.IOException;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * 呼叫 kb-service 的搜尋 API（architecture.md 5.1、9.2）。以呼叫者本人的 Token 與同一個 request id 呼叫，
 * 權限由 kb-service 依角色判斷。不跟隨 redirect，避免 Token 被帶到別處；不重試。
 * 401、403 以相同狀態與錯誤碼回應；其他 4xx 若內容符合 9.3 格式，狀態與錯誤碼原樣轉傳，否則回 503。
 * 逾時、連不上、5xx、非 200 的成功狀態、2xx 但格式不符，回 503 KB_SERVICE_UNAVAILABLE。
 */
@Slf4j
@Component
public class KbSearchClient {

    static final String UNAVAILABLE = "KB_SERVICE_UNAVAILABLE";

    /** 9.3 錯誤碼皆為大寫英文加底線，不符者視為非 9.3 格式。 */
    private static final Pattern ERROR_CODE = Pattern.compile("[A-Z][A-Z0-9_]*");

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public KbSearchClient(RagProperties properties, ObjectMapper objectMapper) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.kbServiceTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        factory.setReadTimeout(properties.kbServiceTimeout());
        this.restClient = RestClient.builder()
                .baseUrl(properties.kbServiceUrl())
                .requestFactory(factory)
                .build();
        this.objectMapper = objectMapper;
    }

    /** 回傳依 score 由高到低排序的結果；kb-service 不套用相關度門檻。 */
    public List<SearchHit> search(String query, int topK, String accessToken, String requestId) {
        ResponseEntity<KbSearchResponse> entity;
        try {
            entity = restClient.post()
                    .uri("/api/kb/search")
                    .headers(headers -> {
                        headers.setBearerAuth(accessToken);
                        if (requestId != null) {
                            headers.set(RequestIdValve.HEADER_NAME, requestId);
                        }
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("query", query, "topK", topK))
                    .retrieve()
                    .toEntity(KbSearchResponse.class);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 401) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "未通過身分驗證",
                        "kb-service 回 401");
            }
            if (status == 403) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "沒有權限執行此操作",
                        "kb-service 回 403");
            }
            throw relayOrUnavailable(e);
        } catch (RuntimeException e) {
            // 逾時、連不上、回應格式不符等，都視為 kb-service 無法使用；不把例外原文交給呼叫端
            throw unavailable("exception=" + e.getClass().getSimpleName());
        }
        if (entity.getStatusCode().value() != HttpStatus.OK.value()) {
            throw unavailable("status=" + entity.getStatusCode().value());
        }
        KbSearchResponse body = entity.getBody();
        if (body == null || body.results() == null) {
            throw unavailable("EMPTY_RESPONSE");
        }
        // 2xx 但格式不符（缺欄位、型別不符、元素為 null）一律回 503，不靜默補預設值
        List<SearchHit> hits = new ArrayList<>(body.results().size());
        for (JsonNode item : body.results()) {
            hits.add(toHit(item));
        }
        return hits;
    }

    /**
     * 依 9.2 檢查單筆結果：sourceType 為非空字串、sourceId 為整數、title 與 content 為字串、score 為數值。
     * 任一不符（含缺欄位或 JSON null）皆回 503，不把例外或預設值交給呼叫端。
     */
    private static SearchHit toHit(JsonNode item) {
        if (item == null || !item.isObject()) {
            throw unavailable("FORMAT_MISMATCH");
        }
        JsonNode sourceType = item.get("sourceType");
        JsonNode sourceId = item.get("sourceId");
        JsonNode title = item.get("title");
        JsonNode content = item.get("content");
        JsonNode score = item.get("score");
        if (sourceType == null || !sourceType.isTextual() || sourceType.asText().isBlank()
                || sourceId == null || !sourceId.isIntegralNumber() || !sourceId.canConvertToLong()
                || title == null || !title.isTextual()
                || content == null || !content.isTextual()
                || score == null || !score.isNumber()) {
            throw unavailable("FORMAT_MISMATCH");
        }
        return new SearchHit(sourceType.asText(), sourceId.asLong(), title.asText(), content.asText(),
                score.asDouble());
    }

    /**
     * 其他 4xx：內容符合 9.3 格式（code、message 皆為字串）的，狀態與錯誤碼原樣轉傳，message 也一併轉給呼叫端，
     * 比照 ticket-service 的做法；無法解析、不符格式或狀態碼不是已知的 HTTP 狀態的，回 503。
     */
    private ApiException relayOrUnavailable(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        HttpStatus relayedStatus = HttpStatus.resolve(status);
        if (e.getStatusCode().is4xxClientError() && relayedStatus != null) {
            try {
                JsonNode body = objectMapper.readTree(e.getResponseBodyAsByteArray());
                JsonNode code = body == null ? null : body.get("code");
                JsonNode message = body == null ? null : body.get("message");
                if (code != null && code.isTextual() && ERROR_CODE.matcher(code.asText()).matches()
                        && message != null && message.isTextual() && !message.asText().isBlank()) {
                    return new ApiException(relayedStatus, code.asText(), message.asText(),
                            "kb-service 回 " + status + "（錯誤碼 " + code.asText() + "）");
                }
            } catch (IOException ignored) {
                // 回應不是 JSON，落到下面的處理
            }
        }
        return unavailable("status=" + status);
    }

    private static ApiException unavailable(String detail) {
        String message = "知識庫服務暫時無法使用";
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE, message,
                "kb-service 無法使用（" + detail + "）");
    }

    /**
     * kb-service 的回應格式（architecture.md 9.2）。元素以 JsonNode 接收，逐欄位檢查型別，
     * 避免 Jackson 的字串轉數字等隱性轉換，也避免缺欄位時被補成 0。
     */
    public record KbSearchResponse(List<JsonNode> results) {
    }
}

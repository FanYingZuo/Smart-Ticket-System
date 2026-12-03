package com.smartticket.aiassist.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.web.RequestIdValve;
import java.net.http.HttpClient;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * 呼叫 ticket-service 的轉派 API。以呼叫者本人的 Token 呼叫，權限由 ticket-service 判斷
 * （本服務沒有自己的身分），並傳遞同一個 request id（architecture.md 4.2）。不重試。
 */
@Slf4j
@Component
public class TicketServiceClient {

    static final String UNAVAILABLE = "TICKET_SERVICE_UNAVAILABLE";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public TicketServiceClient(AssistantProperties properties, ObjectMapper objectMapper) {
        // 不跟隨 redirect，避免 Token 被帶到別處
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.ticketServiceTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        factory.setReadTimeout(properties.ticketServiceTimeout());
        this.restClient = RestClient.builder()
                .baseUrl(properties.ticketServiceUrl())
                .requestFactory(factory)
                .build();
        this.objectMapper = objectMapper;
    }

    AssignResult assign(long ticketId, String team, String accessToken, String requestId) {
        try {
            int status = restClient.put()
                    .uri("/api/tickets/{id}/assign", ticketId)
                    .headers(headers -> {
                        headers.setBearerAuth(accessToken);
                        if (requestId != null) {
                            headers.set(RequestIdValve.HEADER_NAME, requestId);
                        }
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("team", team, "reason", "AI 助理依使用者指令轉派"))
                    .retrieve()
                    .toBodilessEntity()
                    .getStatusCode()
                    .value();
            if (status != 200) {
                return unknown(ticketId, team, "status=" + status);
            }
            return new AssignResult(ticketId, team, true, null, "工單 " + ticketId + " 已轉派給 " + team);
        } catch (RestClientResponseException e) {
            return rejected(ticketId, team, e);
        } catch (RuntimeException e) {
            // 任何非預期例外都當成結果不明，不讓例外原文成為回覆
            return unknown(ticketId, team, e.getClass().getSimpleName());
        }
    }

    /** ticket-service 的 4xx 錯誤訊息是該服務定義的固定文字，直接轉給使用者；其餘視為結果不明。 */
    private AssignResult rejected(long ticketId, String team, RestClientResponseException e) {
        if (e.getStatusCode().is4xxClientError()) {
            try {
                JsonNode body = objectMapper.readTree(e.getResponseBodyAsByteArray());
                if (body != null && body.hasNonNull("code") && body.hasNonNull("message")) {
                    return new AssignResult(ticketId, team, false,
                            body.get("code").asText(), body.get("message").asText());
                }
            } catch (Exception ignored) {
                // 回應不是預期格式，落到下面的處理
            }
        }
        return unknown(ticketId, team, "status=" + e.getStatusCode().value());
    }

    private AssignResult unknown(long ticketId, String team, String detail) {
        log.error("呼叫 ticket-service 轉派失敗：ticketId={}, {}", ticketId, detail);
        return new AssignResult(ticketId, team, false, UNAVAILABLE,
                "無法確認轉派結果，請查詢工單 " + ticketId + " 的狀態後再試");
    }
}

package com.smartticket.ticket.triage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.ticket.web.RequestIdValve;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.endpoint.DefaultClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 以 Client Credentials 身分呼叫 ai-assist-service {@code POST /internal/triage}（architecture.md 4.1、5.1）。
 * Token 由 Spring Security 的 client credentials 流程取得並快取，到期前 60 秒內重新取得。
 *
 * <p>OAuth2 client 的元件刻意不註冊成 Bean：本服務只用它取自己的 Token，
 * 不影響既有的 resource server 過濾鏈與自動設定。建構時不做任何網路呼叫。本類別不寫 log。
 */
@Component
public class TriageClient {

    static final String CLIENT_ID = "ticket-service";

    private final TriageProperties properties;
    private final ObjectMapper objectMapper;
    private final AuthorizedClientServiceOAuth2AuthorizedClientManager clientManager;
    private final HttpClient httpClient;

    public TriageClient(TriageProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clientManager = clientManager(properties);
        // 不跟隨 redirect，避免 Token 被帶到別處
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.timeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private static AuthorizedClientServiceOAuth2AuthorizedClientManager clientManager(TriageProperties properties) {
        InMemoryClientRegistrationRepository registrations = new InMemoryClientRegistrationRepository(
                ClientRegistration.withRegistrationId(CLIENT_ID)
                        .clientId(CLIENT_ID)
                        .clientSecret(properties.clientSecret())
                        .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                        .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                        .tokenUri(properties.tokenUri())
                        .build());

        // 框架預設的 token client 沒有逾時，Keycloak 卡住時建單會一直等
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.tokenTimeout());
        requestFactory.setReadTimeout(properties.tokenTimeout());
        RestTemplate restTemplate = new RestTemplate(List.of(
                new FormHttpMessageConverter(), new OAuth2AccessTokenResponseHttpMessageConverter()));
        restTemplate.setRequestFactory(requestFactory);
        restTemplate.setErrorHandler(new OAuth2ErrorResponseErrorHandler());
        DefaultClientCredentialsTokenResponseClient tokenClient = new DefaultClientCredentialsTokenResponseClient();
        tokenClient.setRestOperations(restTemplate);

        AuthorizedClientServiceOAuth2AuthorizedClientManager manager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(
                        registrations, new InMemoryOAuth2AuthorizedClientService(registrations));
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(builder -> builder.accessTokenResponseClient(tokenClient))
                .build());
        return manager;
    }

    /**
     * @param requestId 目前請求的 request id，可為 null
     * @return 回應內容；欄位值由呼叫端檢查
     * @throws TriageCallException 取不到 Token、逾時、連不上、非 200 或回應無法解析
     */
    public TriageResponse classify(String title, String description, String requestId) {
        String token = accessToken();

        Map<String, String> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("description", description);
        HttpRequest.Builder request = HttpRequest
                .newBuilder(URI.create(properties.url().replaceAll("/+$", "") + "/internal/triage"))
                .timeout(properties.timeout())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofByteArray(toJson(body)));
        if (requestId != null) {
            request.header(RequestIdValve.HEADER_NAME, requestId);
        }

        HttpResponse<byte[]> response = send(request.build());
        int status = response.statusCode();
        if (status == 401 || status == 403) {
            throw new TriageCallException(TriageFailure.AUTH_REJECTED);
        }
        if (status != 200) {
            throw new TriageCallException(TriageFailure.HTTP_ERROR);
        }
        return parse(response.body());
    }

    private String accessToken() {
        try {
            OAuth2AuthorizedClient client = clientManager.authorize(OAuth2AuthorizeRequest
                    .withClientRegistrationId(CLIENT_ID)
                    .principal(CLIENT_ID)
                    .build());
            if (client == null) {
                throw new TriageCallException(TriageFailure.TOKEN_UNAVAILABLE);
            }
            return client.getAccessToken().getTokenValue();
        } catch (RuntimeException e) {
            throw new TriageCallException(TriageFailure.TOKEN_UNAVAILABLE);
        }
    }

    /** 以整體期限等待回應：{@code HttpRequest.timeout} 只涵蓋到收到回應 header，不含讀取內容。 */
    private HttpResponse<byte[]> send(HttpRequest request) {
        CompletableFuture<HttpResponse<byte[]>> future =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            return future.get(properties.timeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new TriageCallException(TriageFailure.TIMEOUT);
        } catch (ExecutionException e) {
            throw new TriageCallException(e.getCause() instanceof HttpTimeoutException ? TriageFailure.TIMEOUT
                    : e.getCause() instanceof IOException ? TriageFailure.CONNECTION_ERROR
                    : TriageFailure.UNEXPECTED_ERROR);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new TriageCallException(TriageFailure.UNEXPECTED_ERROR);
        }
    }

    private byte[] toJson(Map<String, String> body) {
        try {
            return objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            throw new TriageCallException(TriageFailure.UNEXPECTED_ERROR);
        }
    }

    private TriageResponse parse(byte[] body) {
        try {
            JsonNode json = objectMapper.readTree(body);
            if (json == null || !json.isObject()) {
                throw new TriageCallException(TriageFailure.INVALID_RESPONSE);
            }
            return new TriageResponse(text(json, "category"), text(json, "priority"), text(json, "suggestedTeam"));
        } catch (IOException e) {
            throw new TriageCallException(TriageFailure.INVALID_RESPONSE);
        }
    }

    private static String text(JsonNode json, String field) {
        JsonNode value = json.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }
}

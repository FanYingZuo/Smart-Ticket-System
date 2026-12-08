package com.smartticket.aiassist.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.Objects;

/**
 * 以 OAuth2 Resource Server 驗證 Keycloak 發出的 JWT（architecture.md 4.1）：不使用 session、不發 Token。
 * {@code /internal/**} 只接受 {@code SERVICE} 角色；其他路徑的過濾鏈只要求「已通過身分驗證」，
 * 角色檢查在 Controller 呼叫模型之前執行。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(OAuth2ResourceServerProperties.class)
public class SecurityConfig {

    /** 經 API 的操作以此 claim 作為操作者（architecture.md 9.3），缺少時視為無效 Token。 */
    public static final String USERNAME_CLAIM = "preferred_username";

    /** 服務帳號的角色，不是業務角色（architecture.md 4.1）。 */
    private static final String SERVICE_ROLE = "SERVICE";

    private static final String TOKEN_TYPE_CLAIM = "typ";
    private static final String ACCESS_TOKEN_TYPE = "Bearer";

    private static final Duration JWKS_TIMEOUT = Duration.ofSeconds(5);

    /** Swagger UI 與 OpenAPI 文件的路徑（architecture.md 10），只放行這些路徑。 */
    private static final String[] API_DOC_PATTERNS = {
            "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**"};

    /** 健康檢查不需要 Token。獨立一條不做 Token 驗證的鏈，即使帶了無效 Token 或 Keycloak 停止也不受影響。 */
    @Bean
    @Order(1)
    SecurityFilterChain healthFilterChain(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/actuator/health")
                .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }

    /**
     * API 文件（architecture.md 10）不需要 Token。獨立一條只對文件路徑生效的鏈，不做 Token 驗證；
     * 其他路徑仍由下方的 API 過濾鏈要求驗證，本鏈不改變它們的規則。
     */
    @Bean
    @Order(2)
    SecurityFilterChain apiDocsFilterChain(HttpSecurity http) throws Exception {
        return http
                .securityMatcher(API_DOC_PATTERNS)
                .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain apiFilterChain(HttpSecurity http, ObjectMapper objectMapper) throws Exception {
        UnauthorizedEntryPoint entryPoint = new UnauthorizedEntryPoint(objectMapper);
        return http
                .authorizeHttpRequests(authorize -> authorize
                        // error dispatch 只是產生原本那個請求的錯誤回應；直接請求 /error 仍需要 Token
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/internal/**").access((authentication, context) ->
                                new AuthorizationDecision(authentication.get().getPrincipal() instanceof Jwt jwt
                                        && RealmRoles.of(jwt).contains(SERVICE_ROLE)))
                        .anyRequest().authenticated())
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .authenticationEntryPoint(entryPoint)
                        .jwt(Customizer.withDefaults()))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(new ForbiddenHandler(objectMapper)))
                // 只接受 Authorization header 的 Bearer Token、不用 cookie 認證，因此不需要 CSRF 防護
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }

    /**
     * 驗證簽章、issuer、有效期限與 Token 類型。驗證金鑰在第一次收到 Token 時才向 jwk-set-uri 取得，
     * 服務啟動不依賴 Keycloak。issuer 與 jwk-set-uri 分開設定：issuer 是 Token 內的固定字串，
     * 金鑰網址則是服務實際連得到的位址（容器網路）。
     */
    @Bean
    JwtDecoder jwtDecoder(OAuth2ResourceServerProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(JWKS_TIMEOUT);
        requestFactory.setReadTimeout(JWKS_TIMEOUT);
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.getJwt().getJwkSetUri())
                .restOperations(new RestTemplate(requestFactory))
                .build();
        // 預設的時間檢查會放行沒有 exp 的 Token，因此另外要求必須有 exp
        OAuth2TokenValidator<Jwt> requireExpiry =
                new JwtClaimValidator<Object>(JwtClaimNames.EXP, Objects::nonNull);
        // 只接受 access token：ID Token 的簽章與 issuer 相同，要靠 Keycloak 放在內容中的 typ 區分
        OAuth2TokenValidator<Jwt> requireAccessToken =
                new JwtClaimValidator<Object>(TOKEN_TYPE_CLAIM, ACCESS_TOKEN_TYPE::equals);
        OAuth2TokenValidator<Jwt> requireUsername = new JwtClaimValidator<Object>(
                USERNAME_CLAIM, value -> value instanceof String name && !name.isBlank());
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(properties.getJwt().getIssuerUri()),
                requireExpiry, requireAccessToken, requireUsername));
        return decoder;
    }
}

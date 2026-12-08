package com.smartticket.aiassist.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 文件設定（architecture.md 10）：定義 Bearer JWT security scheme，讓 Swagger UI 可貼上 Token 呼叫 API。
 * 文件路徑（/swagger-ui.html、/v3/api-docs）不需要 Token，見 SecurityConfig；其他端點的驗證不變。
 * {@code /internal/**} 只限服務帳號（SERVICE 角色），於文件中註明。
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    /** Security scheme 名稱，供 Controller 的 SecurityRequirement 引用。 */
    public static final String BEARER_SCHEME = "bearerAuth";

    @Bean
    OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("智慧 IT 服務工單 - ai-assist-service")
                        .version("v1")
                        .description("AI 問答、對話式操作，以及供 ticket-service 呼叫的工單分類（architecture.md 9.4）。"))
                .components(new Components().addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("Keycloak 發出的 access token（Authorization: Bearer <token>）。")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
    }
}

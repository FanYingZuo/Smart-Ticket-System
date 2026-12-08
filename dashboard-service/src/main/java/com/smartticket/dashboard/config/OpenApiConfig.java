package com.smartticket.dashboard.config;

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
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    /** Security scheme 名稱，供 Controller 的 SecurityRequirement 引用。 */
    public static final String BEARER_SCHEME = "bearerAuth";

    @Bean
    OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("智慧 IT 服務工單 - dashboard-service")
                        .version("v1")
                        .description("工單 SLA 達成率與工程師負載統計，讀取 CQRS 讀取模型 ticket_sla_views（architecture.md 9.5）。只限 ADMIN。"))
                .components(new Components().addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("Keycloak 發出的 access token（Authorization: Bearer <token>）。")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
    }
}

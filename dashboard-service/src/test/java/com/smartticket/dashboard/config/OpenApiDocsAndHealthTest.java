package com.smartticket.dashboard.config;

import com.smartticket.dashboard.security.TestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * API 文件（architecture.md 10）、健康檢查（9.5）與其安全邊界（4.1）：
 * 文件與健康檢查不需 Token，統計端點仍須 Token。
 */
@SpringBootTest
@AutoConfigureMockMvc
class OpenApiDocsAndHealthTest {

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    void healthIsUpWithoutToken() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void openApiDocumentIsReadableWithoutTokenAndDeclaresBearerScheme() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("智慧 IT 服務工單 - dashboard-service"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.type").value("http"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.bearerFormat").value("JWT"))
                .andExpect(jsonPath("$.security[0].bearerAuth").exists())
                .andExpect(jsonPath("$.paths['/api/dashboard/sla'].get.summary").value("SLA 達成率"))
                .andExpect(jsonPath("$.paths['/api/dashboard/sla'].get.responses['400']").exists())
                .andExpect(jsonPath("$.paths['/api/dashboard/engineer-load'].get.responses['403']").exists());
    }

    @Test
    void swaggerUiIsNotBehindAuthentication() throws Exception {
        int status = mockMvc.perform(get("/swagger-ui.html")).andReturn().getResponse().getStatus();
        assertThat(status).as("Swagger UI 路徑不需要 Token").isIn(200, 302);
    }

    @Test
    void statisticsEndpointsStillRequireTokenWhenDocsArePublic() throws Exception {
        mockMvc.perform(get("/api/dashboard/sla"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mockMvc.perform(get("/api/dashboard/engineer-load"))
                .andExpect(status().isUnauthorized());
    }
}

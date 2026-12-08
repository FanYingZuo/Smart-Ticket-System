package com.smartticket.dashboard.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 權限（architecture.md 4.1、9.5）：只限 ADMIN；多業務角色、非 ADMIN 回 403；未帶或無效 Token 回 401。 */
@SpringBootTest
@AutoConfigureMockMvc
class AuthorizationTest {

    private static final String SLA = "/api/dashboard/sla";
    private static final String LOAD = "/api/dashboard/engineer-load";

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    void missingTokenIsUnauthorized() throws Exception {
        mockMvc.perform(get(SLA)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"));
        mockMvc.perform(get(LOAD)).andExpect(status().isUnauthorized());
    }

    @Test
    void malformedTokenIsUnauthorizedWithInvalidTokenChallenge() throws Exception {
        mockMvc.perform(get(LOAD).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("Token 無效"))
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\""));
    }

    @Test
    void adminCanReadBothEndpoints() throws Exception {
        perform(SLA, "ADMIN").andExpect(status().isOk());
        perform(LOAD, "ADMIN").andExpect(status().isOk());
    }

    @Test
    void nonAdminRolesAreForbidden() throws Exception {
        for (String endpoint : new String[] {SLA, LOAD}) {
            perform(endpoint, "EMPLOYEE").andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
            perform(endpoint, "ENGINEER").andExpect(status().isForbidden());
            perform(endpoint, "offline_access").andExpect(status().isForbidden());
            // 有效 Token 但沒有任何角色
            mockMvc.perform(get(endpoint).header(HttpHeaders.AUTHORIZATION, TestTokens.bearer()))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void adminCombinedWithAnotherBusinessRoleIsForbidden() throws Exception {
        perform(SLA, "ADMIN", "ENGINEER").andExpect(status().isForbidden());
        perform(LOAD, "ADMIN", "EMPLOYEE").andExpect(status().isForbidden());
    }

    /** 權限先於參數檢查：非管理者即使參數不合法，也只收到 403。 */
    @Test
    void forbiddenBeforeParameterValidation() throws Exception {
        perform(SLA + "?from=not-a-time", "EMPLOYEE").andExpect(status().isForbidden());
        perform(SLA + "?from=not-a-time", "ADMIN").andExpect(status().isBadRequest());
    }

    private ResultActions perform(String uri, String... roles) throws Exception {
        var request = get(uri);
        if (roles.length > 0) {
            request.header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(roles));
        }
        return mockMvc.perform(request);
    }
}

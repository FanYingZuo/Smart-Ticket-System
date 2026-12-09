package com.smartticket.aiassist.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.security.TestTokens;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * API 文件（architecture.md 10）與其安全邊界（4.1）：文件路徑不需 Token，業務端點與 /internal/** 仍須 Token。
 * 不連外、不呼叫真實的 OpenAI 或 ticket-service。
 */
@SpringBootTest(properties = "spring.ai.openai.api-key=test-fake-key")
@AutoConfigureMockMvc
class OpenApiDocsTest {

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    void openApiDocumentIsReadableWithoutTokenAndDeclaresBearerScheme() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("智慧 IT 服務工單 - ai-assist-service"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.type").value("http"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
                .andExpect(jsonPath("$.security[0].bearerAuth").exists())
                .andExpect(jsonPath("$.paths['/api/assistant/ask'].post.summary").value("RAG 問答"))
                .andExpect(jsonPath("$.paths['/api/assistant/chat'].post.responses['503']").exists())
                .andExpect(jsonPath("$.paths['/internal/triage'].post.summary").value("工單分類（只限服務帳號）"));
    }

    /** 問答的 API 說明與實作一致（architecture.md 5.1、5.4）：judgedBy 四個值、Jev 判斷與退回門檻、不套相關度門檻。 */
    @Test
    void askDocumentationDescribesJevGate() throws Exception {
        String doc = mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode root = new ObjectMapper().readTree(doc);

        String description = root.at("/paths/~1api~1assistant~1ask/post/description").asText();
        assertThat(description).contains("Jev", "judgedBy=JEV", "judgedBy=THRESHOLD", "judgedBy=NO_RESULTS",
                "judgedBy=DISABLED", "不再套相關度門檻", "ai.jev.ask-timeout");
        String ok = root.at("/paths/~1api~1assistant~1ask/post/responses/200/description").asText();
        assertThat(ok).contains("JEV", "THRESHOLD", "NO_RESULTS", "DISABLED");

        JsonNode judgedBy = root.at("/components/schemas/AskReply/properties/judgedBy");
        assertThat(judgedBy.get("description").asText()).contains("JEV", "THRESHOLD", "NO_RESULTS", "DISABLED");
        assertThat(judgedBy.get("enum")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder("JEV", "THRESHOLD", "NO_RESULTS", "DISABLED");
    }

    @Test
    void swaggerUiIsNotBehindAuthentication() throws Exception {
        // 目前 SpringDoc 會把 /swagger-ui.html 轉向 /swagger-ui/index.html；重點是不回 401 或 403
        int status = mockMvc.perform(get("/swagger-ui.html")).andReturn().getResponse().getStatus();
        assertThat(status).as("Swagger UI 路徑不需要 Token").isIn(200, 302);
    }

    @Test
    void businessAndInternalEndpointsStillRequireToken() throws Exception {
        mockMvc.perform(post("/api/assistant/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"你好\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mockMvc.perform(post("/internal/triage")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"VPN\"}"))
                .andExpect(status().isUnauthorized());
    }
}

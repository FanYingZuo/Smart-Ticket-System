package com.smartticket.kb.config;

import com.smartticket.kb.rag.KbVectorStore;
import com.smartticket.kb.security.TestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * API 文件（architecture.md 10）與其安全邊界（4.1）：文件路徑不需 Token，業務端點仍須 Token。
 */
@SpringBootTest
@AutoConfigureMockMvc
class OpenApiDocsTest {

    /** 不呼叫真實的 Chroma 與 OpenAI；這裡只測文件與安全設定。 */
    @MockBean
    private KbVectorStore kbVectorStore;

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
                .andExpect(jsonPath("$.info.title").value("智慧 IT 服務工單 - kb-service"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.type").value("http"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
                .andExpect(jsonPath("$.security[0].bearerAuth").exists())
                .andExpect(jsonPath("$.paths['/api/articles'].post.summary").value("新增知識庫文章"))
                .andExpect(jsonPath("$.paths['/api/kb/search'].post.responses['503']").exists())
                .andExpect(jsonPath("$.paths['/api/kb/reindex'].post.responses['403']").exists());
    }

    @Test
    void swaggerUiIsNotBehindAuthentication() throws Exception {
        // 目前 SpringDoc 會把 /swagger-ui.html 轉向 /swagger-ui/index.html；重點是不回 401 或 403
        int status = mockMvc.perform(get("/swagger-ui.html")).andReturn().getResponse().getStatus();
        assertThat(status).as("Swagger UI 路徑不需要 Token").isIn(200, 302);
    }

    @Test
    void businessEndpointsStillRequireTokenWhenDocsArePublic() throws Exception {
        mockMvc.perform(get("/api/articles"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mockMvc.perform(get("/api/articles/1"))
                .andExpect(status().isUnauthorized());
    }
}

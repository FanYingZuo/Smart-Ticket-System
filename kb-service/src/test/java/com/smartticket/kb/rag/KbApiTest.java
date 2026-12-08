package com.smartticket.kb.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.kb.repository.ArticleRepository;
import com.smartticket.kb.security.TestTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * /api/kb/search 與 /api/kb/reindex 的 HTTP 行為（architecture.md 5.1、9.2、9.3）。
 * 向量庫以假物件取代，測試不呼叫真實的 OpenAI 與 Chroma。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class KbApiTest {

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ArticleRepository articleRepository;

    @MockBean
    private KbVectorStore kbVectorStore;

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    @BeforeEach
    void clean() {
        articleRepository.deleteAll();
    }

    @ParameterizedTest(name = "{0}: search status={1}")
    @CsvSource({
            "EMPLOYEE,              200",
            "ENGINEER,              200",
            "ADMIN,                 200",
            "NONE,                  403",
            "offline_access,        403",
            "EMPLOYEE+ENGINEER,     403"
    })
    void searchRequiresExactlyOneBusinessRole(String roles, int status) throws Exception {
        HttpResponse<String> response = post("/api/kb/search", token(roles), "{\"query\":\"印表機\"}");

        assertThat(response.statusCode()).isEqualTo(status);
    }

    @ParameterizedTest(name = "{0}: reindex status={1}")
    @CsvSource({
            "ADMIN,                 200",
            "ENGINEER,              403",
            "EMPLOYEE,              403",
            "EMPLOYEE+ENGINEER,     403"
    })
    void reindexIsAdminOnly(String roles, int status) throws Exception {
        HttpResponse<String> response = post("/api/kb/reindex", token(roles), null);

        assertThat(response.statusCode()).isEqualTo(status);
    }

    @Test
    void reindexReturnsCounts() throws Exception {
        HttpResponse<String> response = post("/api/kb/reindex", token("ADMIN"), null);

        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("indexedArticles").asInt()).isZero();
        assertThat(body.path("failedArticles").asInt()).isZero();
    }

    @Test
    void missingTokenIsUnauthorized() throws Exception {
        HttpResponse<String> response = post("/api/kb/search", null, "{\"query\":\"印表機\"}");

        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void forbiddenIsReturnedBeforeRequestBodyIsValidated() throws Exception {
        HttpResponse<String> response = post("/api/kb/search", token("NONE"), "{\"query\":\"   \"}");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("FORBIDDEN");
    }

    @Test
    void invalidQueryIsValidationFailure() throws Exception {
        HttpResponse<String> response = post("/api/kb/search", token("ENGINEER"), "{\"query\":\"   \"}");

        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(body.path("fieldErrors").has("query")).isTrue();
    }

    @Test
    void embeddingOrChromaFailureIsServiceUnavailable() throws Exception {
        when(kbVectorStore.similaritySearch(any(SearchRequest.class)))
                .thenThrow(new EmbeddingException("embedding 失敗", null));

        HttpResponse<String> response = post("/api/kb/search", token("EMPLOYEE"), "{\"query\":\"印表機\"}");

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(objectMapper.readTree(response.body()).path("code").asText())
                .isEqualTo("KB_SEARCH_UNAVAILABLE");
    }

    @Test
    void resultsOfDeletedArticlesAreFilteredAndResponseShapeMatchesSpec() throws Exception {
        when(kbVectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                Document.builder().id("ARTICLE-999-0").text("殘留段落")
                        .metadata(Map.of("sourceType", "ARTICLE", "sourceId", 999L, "title", "已刪", "chunkIndex", 0))
                        .score(0.95).build(),
                Document.builder().id("TICKET-7-0").text("解法段落")
                        .metadata(Map.of("sourceType", "TICKET", "sourceId", 7L, "title", "工單", "chunkIndex", 0))
                        .score(0.6).build()));

        HttpResponse<String> response = post("/api/kb/search", token("ENGINEER"), "{\"query\":\"印表機\",\"topK\":3}");

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode results = objectMapper.readTree(response.body()).path("results");
        assertThat(results).hasSize(1);
        JsonNode first = results.get(0);
        assertThat(first.path("sourceType").asText()).isEqualTo("TICKET");
        assertThat(first.path("sourceId").asLong()).isEqualTo(7L);
        assertThat(first.path("title").asText()).isEqualTo("工單");
        assertThat(first.path("content").asText()).isEqualTo("解法段落");
        assertThat(first.path("score").asDouble()).isEqualTo(0.6);
    }

    private HttpResponse<String> post(String path, String token, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        builder.POST(body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** roles 以 + 分隔；NONE 表示沒有 realm_access；null 表示不帶 Token（呼叫端另行處理）。 */
    private static String token(String roles) {
        var claims = TestTokens.claims();
        if (!roles.equals("NONE")) {
            claims.claim("realm_access", Map.of("roles", List.of(roles.split("\\+"))));
        }
        return TestTokens.sign(claims.build());
    }
}

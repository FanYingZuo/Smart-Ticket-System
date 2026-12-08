package com.smartticket.kb.article;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.kb.entity.Article;
import com.smartticket.kb.rag.KbVectorStore;
import com.smartticket.kb.repository.ArticleRepository;
import com.smartticket.kb.security.TestTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 文章 CRUD API（architecture.md 4.1、4.2、9.2、9.3）。使用真實內嵌 Tomcat，才能驗證錯誤紀錄。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1"})
@ExtendWith(OutputCaptureExtension.class)
class ArticleApiTest {

    private static final String PATH = "/api/articles";

    /** 文章異動會同步索引；這裡以假物件取代向量庫，測試不呼叫真實的 OpenAI 與 Chroma。 */
    @MockBean
    private KbVectorStore kbVectorStore;
    /** 使用者輸入值都含此字串；任何 log 都不得出現 */
    private static final String SECRET = "FAKESECRET";

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ArticleRepository articleRepository;

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    @BeforeEach
    void clean() {
        articleRepository.deleteAll();
    }

    // 權限矩陣

    /** roles 以 + 分隔；NONE 表示沒有 realm_access。 */
    @ParameterizedTest(name = "{0}: read={1} create={2} update={3} delete={4}")
    @CsvSource({
            "EMPLOYEE,                200, 403, 403, 403",
            "ENGINEER,                200, 201, 200, 403",
            "ADMIN,                   200, 201, 200, 204",
            "EMPLOYEE+offline_access, 200, 403, 403, 403",
            "NONE,                    403, 403, 403, 403",
            "offline_access,          403, 403, 403, 403",
            "EMPLOYEE+ENGINEER,       403, 403, 403, 403",
            "EMPLOYEE+ADMIN,          403, 403, 403, 403",
            "ENGINEER+ADMIN,          403, 403, 403, 403",
            "EMPLOYEE+ENGINEER+ADMIN, 403, 403, 403, 403",
    })
    void permissionMatrix(String roles, int read, int create, int update, int delete) throws Exception {
        long id = saved("title", "content", "network").getId();
        String token = token(roles);
        String body = json("new title", "new content", null);

        assertThat(send("GET", PATH, token, null).statusCode()).isEqualTo(read);
        assertThat(send("GET", PATH + "/" + id, token, null).statusCode()).isEqualTo(read);
        assertThat(send("POST", PATH, token, body).statusCode()).isEqualTo(create);
        assertThat(send("PUT", PATH + "/" + id, token, body).statusCode()).isEqualTo(update);
        assertThat(send("DELETE", PATH + "/" + id, token, null).statusCode()).isEqualTo(delete);

        assertThat(articleRepository.count()).isEqualTo(1 + (create == 201 ? 1 : 0) - (delete == 204 ? 1 : 0));
    }

    /** 權限檢查在解析請求內容、參數與查詢資料之前。 */
    @ParameterizedTest(name = "{0} {1} {2}")
    @CsvSource(delimiter = '|', value = {
            "POST   | /api/articles        | {not json",
            "POST   | /api/articles        | {}",
            "GET    | /api/articles?size=0 |",
            "GET    | /api/articles/999999 |",
            "GET    | /api/articles/abc    |",
            "PUT    | /api/articles/999999 | {}",
            "DELETE | /api/articles/999999 |",
    })
    void multipleRoles_areForbiddenBeforeAnythingElse(String method, String path, String body) throws Exception {
        assertError(send(method, path, token("ENGINEER+ADMIN"), body), 403, "FORBIDDEN");
    }

    @Test
    void missingOrInvalidToken_returns401() throws Exception {
        assertError(send("GET", PATH, null, null), 401, "UNAUTHORIZED");
        assertError(send("POST", PATH, "not-a-jwt", "{}"), 401, "UNAUTHORIZED");
    }

    // 新增、查詢、更新、刪除

    @Test
    void create_storesArticleAndIgnoresServerFields() throws Exception {
        String body = "{\"id\":12345,\"title\":\"VPN 連線\",\"content\":\"步驟一\\n步驟二\",\"category\":\"network\","
                + "\"createdAt\":\"2000-01-01T00:00:00\",\"updatedAt\":\"2000-01-01T00:00:00\"}";

        HttpResponse<String> response = send("POST", PATH, token("ENGINEER"), body);

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode created = read(response);
        assertThat(created.get("id").asLong()).isNotEqualTo(12345);
        assertThat(created.get("title").asText()).isEqualTo("VPN 連線");
        assertThat(created.get("content").asText()).isEqualTo("步驟一\n步驟二");
        assertThat(created.get("category").asText()).isEqualTo("network");
        assertThat(time(created, "createdAt")).isAfter(LocalDateTime.of(2020, 1, 1, 0, 0));
        assertThat(time(created, "updatedAt")).isEqualTo(time(created, "createdAt"));
        assertThat(read(send("GET", PATH + "/" + created.get("id").asLong(), token("EMPLOYEE"), null)))
                .isEqualTo(created);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void blankCategory_isStoredAsNull(String category) throws Exception {
        JsonNode created = read(send("POST", PATH, token("ADMIN"), json("t", "c", category)));

        assertThat(created.get("category").isNull()).isTrue();
    }

    @Test
    void update_replacesWholeArticleAndReturnsNewUpdatedAt() throws Exception {
        JsonNode created = read(send("POST", PATH, token("ADMIN"), json("old", "old content", "network")));
        String path = PATH + "/" + created.get("id").asLong();
        Thread.sleep(20);

        HttpResponse<String> response = send("PUT", path, token("ENGINEER"),
                "{\"title\":\"新標題\",\"content\":\"新內容\",\"id\":999999,\"createdAt\":\"2000-01-01T00:00:00\"}");

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode updated = read(response);
        assertThat(updated.get("id")).isEqualTo(created.get("id"));
        assertThat(updated.get("title").asText()).isEqualTo("新標題");
        assertThat(updated.get("content").asText()).isEqualTo("新內容");
        assertThat(updated.get("category").isNull()).isTrue();
        assertThat(time(updated, "createdAt")).isEqualTo(time(created, "createdAt"));
        assertThat(time(updated, "updatedAt")).isAfter(time(created, "updatedAt"));
        assertThat(read(send("GET", path, token("ADMIN"), null))).isEqualTo(updated);
        assertThat(articleRepository.count()).isEqualTo(1);
    }

    @Test
    void delete_returns204AndArticleIsGone() throws Exception {
        String path = PATH + "/" + saved("t", "c", null).getId();

        HttpResponse<String> response = send("DELETE", path, token("ADMIN"), null);

        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(response.body()).isEmpty();
        assertError(send("GET", path, token("ADMIN"), null), 404, "ARTICLE_NOT_FOUND");
        assertError(send("DELETE", path, token("ADMIN"), null), 404, "ARTICLE_NOT_FOUND");
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "PUT", "DELETE"})
    void missingArticle_returns404(String method) throws Exception {
        String body = method.equals("PUT") ? json("t", "c", null) : null;

        assertError(send(method, PATH + "/999999", token("ADMIN"), body), 404, "ARTICLE_NOT_FOUND");
        assertThat(articleRepository.count()).isZero();
    }

    // 驗證

    @Test
    void lengthLimits_acceptMaximumWithChineseText() throws Exception {
        String title = "標".repeat(255);
        String content = "內".repeat(20000);
        String category = "類".repeat(255);

        HttpResponse<String> response = send("POST", PATH, token("ENGINEER"), json(title, content, category));

        assertThat(response.statusCode()).isEqualTo(201);
        Article stored = articleRepository.findById(read(response).get("id").asLong()).orElseThrow();
        assertThat(stored.getTitle()).isEqualTo(title);
        assertThat(stored.getContent()).isEqualTo(content);
        assertThat(stored.getCategory()).isEqualTo(category);
    }

    @ParameterizedTest
    @CsvSource({"title, 256", "content, 20001", "category, 256"})
    void overLengthLimit_returns400ForCreateAndUpdate(String field, int length) throws Exception {
        long id = saved("t", "c", null).getId();
        Map<String, String> values = new LinkedHashMap<>(Map.of("title", "t", "content", "c"));
        values.put(field, "x".repeat(length));
        String body = objectMapper.writeValueAsString(values);

        for (HttpResponse<String> response : List.of(
                send("POST", PATH, token("ADMIN"), body),
                send("PUT", PATH + "/" + id, token("ADMIN"), body))) {
            assertError(response, 400, "VALIDATION_FAILED");
            assertThat(fieldErrors(response)).containsExactly(field);
        }
        assertThat(articleRepository.count()).isEqualTo(1);
        assertThat(articleRepository.findById(id).orElseThrow().getTitle()).isEqualTo("t");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "{\"title\":null,\"content\":null}",
            "{\"title\":\"\",\"content\":\"\"}",
            "{\"title\":\"　 \",\"content\":\"\\n\\t\"}",
    })
    void missingOrBlankRequiredFields_return400(String body) throws Exception {
        HttpResponse<String> response = send("POST", PATH, token("ADMIN"), body);

        assertError(response, 400, "VALIDATION_FAILED");
        assertThat(fieldErrors(response)).containsExactlyInAnyOrder("title", "content");
        assertThat(articleRepository.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "{not json"})
    void unreadableBody_returns400(String body) throws Exception {
        assertError(send("POST", PATH, token("ADMIN"), body), 400, "VALIDATION_FAILED");
    }

    @Test
    void nonNumericId_returns400() throws Exception {
        assertError(send("GET", PATH + "/abc", token("ADMIN"), null), 400, "VALIDATION_FAILED");
    }

    // 清單

    @Test
    void list_defaultsToNewestFirstWithTotals() throws Exception {
        for (int i = 0; i < 25; i++) {
            saved("article-" + i, "c", null);
        }

        JsonNode first = read(send("GET", PATH, token("EMPLOYEE"), null));

        assertThat(first.get("page").asInt()).isZero();
        assertThat(first.get("size").asInt()).isEqualTo(20);
        assertThat(first.get("totalElements").asLong()).isEqualTo(25);
        assertThat(first.get("totalPages").asInt()).isEqualTo(2);
        assertThat(titles(first)).hasSize(20).startsWith("article-24", "article-23");
        assertThat(titles(read(send("GET", PATH + "?page=1", token("EMPLOYEE"), null))))
                .containsExactly("article-4", "article-3", "article-2", "article-1", "article-0");
        assertThat(titles(read(send("GET", PATH + "?size=100", token("EMPLOYEE"), null)))).hasSize(25);
    }

    @Test
    void list_filtersByCategoryAndSorts() throws Exception {
        saved("b", "c", "network");
        saved("a", "c", "network");
        saved("z", "c", "hardware");
        saved("n", "c", null);

        JsonNode filtered = read(send("GET", PATH + "?category=network&sort=title&size=1", token("ENGINEER"), null));

        assertThat(titles(filtered)).containsExactly("a");
        assertThat(filtered.get("totalElements").asLong()).isEqualTo(2);
        assertThat(filtered.get("totalPages").asInt()).isEqualTo(2);
        assertThat(titles(read(send("GET", PATH + "?sort=title,desc", token("ENGINEER"), null))))
                .containsExactly("z", "n", "b", "a");
        assertThat(read(send("GET", PATH + "?category=none", token("ENGINEER"), null))
                .get("totalElements").asLong()).isZero();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "page=-1               | page",
            "page=abc              | page",
            "page=2147483647       | page",
            "size=0                | size",
            "size=101              | size",
            "size=                 | size",
            "size=1&size=2         | size",
            "sort=content          | sort",
            "sort=title,up         | sort",
            "sort=title,asc,id     | sort",
            "category=             | category",
            "category=a&category=b | category",
    })
    void invalidQueryParameters_return400(String query, String field) throws Exception {
        HttpResponse<String> response = send("GET", PATH + "?" + query, token("ADMIN"), null);

        assertError(response, 400, "VALIDATION_FAILED");
        assertThat(fieldErrors(response)).containsExactly(field);
    }

    // 錯誤紀錄

    @ParameterizedTest(name = "{0} {1} -> {3} {4}")
    @CsvSource(delimiter = '|', value = {
            "GET  | /api/articles/999999          | ADMIN    | 404 | ARTICLE_NOT_FOUND | 找不到知識庫文章 999999",
            "POST | /api/articles                 | EMPLOYEE | 403 | FORBIDDEN         | 沒有權限執行此操作",
            "GET  | /api/articles?size=FAKESECRET | ADMIN    | 400 | VALIDATION_FAILED | 查詢參數驗證失敗：size",
            "POST | /api/articles                 | ADMIN    | 400 | VALIDATION_FAILED | 請求內容驗證失敗：title",
    })
    void errors_areLoggedOnceWithCodeAndWithoutUserValues(String method, String path, String role,
            int status, String code, String reason, CapturedOutput output) throws Exception {
        int start = output.getAll().length();
        String requestId = UUID.randomUUID().toString();
        // title 超過上限，讓有權限的 POST 落在欄位驗證失敗
        String body = method.equals("POST") ? json(SECRET.repeat(30), SECRET, SECRET) : null;

        HttpResponse<String> response = send(method, path, token(role), body, requestId);

        assertThat(response.statusCode()).isEqualTo(status);
        String log = awaitRecord(output, start, requestId);
        String logPath = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        assertThat(log.lines().filter(line -> line.contains(" WARN [") || line.contains(" ERROR [")))
                .singleElement()
                .satisfies(line -> assertThat(line).contains(" WARN [" + requestId + "] ", "ErrorLogValve",
                        method + " " + logPath + " -> " + status + " " + code + "：" + reason));
        assertThat(log).doesNotContain(SECRET);
    }

    // 輔助方法

    private Article saved(String title, String content, String category) throws InterruptedException {
        Article article = new Article();
        article.setTitle(title);
        article.setContent(content);
        article.setCategory(category);
        // 讓每筆的 createdAt 不同，預設排序才可預期
        Thread.sleep(2);
        return articleRepository.saveAndFlush(article);
    }

    private static String token(String roles) {
        var claims = TestTokens.claims();
        if (!roles.equals("NONE")) {
            claims.claim("realm_access", Map.of("roles", List.of(roles.split("\\+"))));
        }
        return TestTokens.sign(claims.build());
    }

    private String json(String title, String content, String category) throws Exception {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("title", title);
        values.put("content", content);
        values.put("category", category);
        return objectMapper.writeValueAsString(values);
    }

    private HttpResponse<String> send(String method, String path, String token, String body) throws Exception {
        return send(method, path, token, body, UUID.randomUUID().toString());
    }

    /** body 為 null 表示不帶請求內容。 */
    private HttpResponse<String> send(String method, String path, String token, String body, String requestId)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header("X-Request-Id", requestId)
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private JsonNode read(HttpResponse<String> response) throws Exception {
        return objectMapper.readTree(response.body());
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        JsonNode body = read(response);
        assertThat(body.get("code").asText()).isEqualTo(code);
        assertThat(body.get("message").asText()).isNotBlank();
    }

    private List<String> fieldErrors(HttpResponse<String> response) throws Exception {
        List<String> fields = new ArrayList<>();
        read(response).get("fieldErrors").fieldNames().forEachRemaining(fields::add);
        return fields;
    }

    private static List<String> titles(JsonNode page) {
        List<String> titles = new ArrayList<>();
        page.get("content").forEach(article -> titles.add(article.get("title").asText()));
        return titles;
    }

    private static LocalDateTime time(JsonNode article, String field) {
        return LocalDateTime.parse(article.get(field).asText());
    }

    /** 紀錄在回應送出之後才寫入，需要等待。 */
    private static String awaitRecord(CapturedOutput output, int start, String requestId)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (output.getAll().substring(start).lines()
                    .anyMatch(line -> line.contains("ErrorLogValve") && line.contains("[" + requestId + "]"))) {
                Thread.sleep(100);
                return output.getAll().substring(start);
            }
            Thread.sleep(20);
        }
        throw new AssertionError("沒有出現錯誤紀錄，實際輸出：\n" + output.getAll().substring(start));
    }
}

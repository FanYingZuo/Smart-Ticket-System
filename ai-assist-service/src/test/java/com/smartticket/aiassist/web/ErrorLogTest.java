package com.smartticket.aiassist.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartticket.aiassist.security.TestTokens;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 錯誤紀錄（architecture.md 4.2）。斷言針對整個 console 輸出（涵蓋所有 logger），並使用真實內嵌 Tomcat。
 * 單一工作執行緒：下一個請求開始處理時，前一個請求的紀錄必定已寫完。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.ai.openai.api-key=test-fake-key",
        "server.tomcat.threads.max=1",
        "server.tomcat.threads.min-spare=1"
})
@Import(ErrorLogTest.BoomController.class)
@ExtendWith(OutputCaptureExtension.class)
class ErrorLogTest {

    /** 所有假的敏感值與使用者輸入值都含此字串；任何 log 都不得出現 */
    private static final String SECRET = "FAKESECRET";

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @ParameterizedTest(name = "{0} {1} -> {2}")
    @CsvSource({
            "GET,    /no-such-path,         404, 路徑不存在",
            "GET,    /api/assistant/chat,   405, 此路徑不支援該請求方法",
    })
    void frameworkErrors_areLoggedOnceWithoutQueryOrToken(
            String method, String path, int status, String reason, CapturedOutput output) throws Exception {
        Result result = send(output, method, path + "?key=" + SECRET, TestTokens.valid(), null, null);

        assertThat(result.status()).isEqualTo(status);
        assertSingleRecord(result, "WARN", method + " " + path + " -> " + status + "：" + reason);
    }

    @Test
    void unsupportedMediaType_isLoggedWithoutContentType(CapturedOutput output) throws Exception {
        Result result = send(output, "POST", "/api/assistant/chat", TestTokens.valid(), "text/" + SECRET, SECRET);

        assertThat(result.status()).isEqualTo(415);
        assertSingleRecord(result, "WARN", "POST /api/assistant/chat -> 415：不支援的 Content-Type");
    }

    @Test
    void validationFailure_logsFieldAndRuleButNotValue(CapturedOutput output) throws Exception {
        Result result = send(output, "POST", "/api/assistant/chat", TestTokens.valid(), "application/json",
                "{\"message\":\"" + SECRET.repeat(300) + "\"}");

        assertThat(result.status()).isEqualTo(400);
        assertSingleRecord(result, "WARN", "POST /api/assistant/chat -> 400 VALIDATION_FAILED："
                + "請求內容驗證失敗：message 違反 Size（長度不可超過 2000 個字元）");
    }

    @Test
    void unreadableBody_isLoggedWithoutContent(CapturedOutput output) throws Exception {
        Result result = send(output, "POST", "/api/assistant/chat", TestTokens.valid(), "application/json",
                "{\"message\": " + SECRET);

        assertThat(result.status()).isEqualTo(400);
        assertSingleRecord(result, "WARN",
                "POST /api/assistant/chat -> 400 VALIDATION_FAILED：請求內容缺漏或不是合法的 JSON");
    }

    @Test
    void authenticationLayerErrors_areLoggedOnce(CapturedOutput output) throws Exception {
        Result unauthorized = send(output, "POST", "/internal/triage", null, "application/json", SECRET);
        assertThat(unauthorized.status()).isEqualTo(401);
        assertSingleRecord(unauthorized, "WARN", "POST /internal/triage -> 401 UNAUTHORIZED：未帶 Bearer Token");

        String token = TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("ADMIN"))).build());
        Result forbidden = send(output, "POST", "/internal/triage", token, "application/json", SECRET);
        assertThat(forbidden.status()).isEqualTo(403);
        assertThat(forbidden.log()).doesNotContain(token);
        assertSingleRecord(forbidden, "WARN", "POST /internal/triage -> 403 FORBIDDEN：沒有權限執行此操作");
    }

    @Test
    void unhandledException_isLoggedAsErrorWithSanitizedStack(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/test/boom", TestTokens.valid(), null, null);

        assertThat(result.status()).isEqualTo(500);
        assertThat(result.log())
                .containsOnlyOnce("GET /test/boom -> 500")
                .containsPattern(" ERROR \\[" + result.requestId() + "\\] ")
                .contains("GET /test/boom -> 500：伺服器內部錯誤；例外類型 java.lang.IllegalStateException")
                .contains("\tat " + BoomController.class.getName() + ".boom(ErrorLogTest.java:")
                .doesNotContain(SECRET);
    }

    private static void assertSingleRecord(Result result, String level, String line) {
        List<String> records = result.log().lines().filter(text -> text.contains(" -> ")).toList();
        assertThat(records).singleElement().asString()
                .contains(" " + level + " [" + result.requestId() + "] ")
                .endsWith(line);
        assertThat(result.log()).doesNotContain(SECRET);
    }

    private record Result(int status, String requestId, String log) {
    }

    private Result send(CapturedOutput output, String method, String path, String token,
            String contentType, String body) throws Exception {
        String id = UUID.randomUUID().toString();
        int start = output.getAll().length();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header("X-Request-Id", id)
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.headers().firstValue("X-Request-Id")).contains(id);
        // 紀錄在回應送出之後才寫入：再送一個不會產生紀錄的請求，單一工作執行緒保證前一筆已寫完
        client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
                .timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.discarding());
        return new Result(response.statusCode(), id, output.getAll().substring(start));
    }

    @RestController
    static class BoomController {

        @GetMapping("/test/boom")
        String boom() {
            throw new IllegalStateException("password=" + SECRET);
        }
    }
}

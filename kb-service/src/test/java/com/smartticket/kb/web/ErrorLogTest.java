package com.smartticket.kb.web;

import com.smartticket.kb.entity.Article;
import com.smartticket.kb.repository.ArticleRepository;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import com.smartticket.kb.security.TestTokens;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 錯誤紀錄（architecture.md 4.2）。kb-service 尚無 controller 與 @RestControllerAdvice，
 * 以測試用 controller 驗證框架處理的錯誤。斷言針對整個 console 輸出（涵蓋所有 logger），並使用真實內嵌 Tomcat。
 * 單一工作執行緒：下一個請求開始處理時，前一個請求的紀錄必定已寫完。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1"})
@Import({ErrorLogTest.TestController.class, ErrorLogTest.AuthFilterConfig.class})
@ExtendWith(OutputCaptureExtension.class)
class ErrorLogTest {

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    private static final String REQUEST_ID_HEADER = "X-Request-Id";
    private static final String JSON = "application/json";
    /** 此前綴的請求只接受 XML 回應 */
    private static final String XML_PREFIX = "/test/xml/";
    private static final String COMMITTED_NOTE = "回應已送出，用戶端收到的狀態可能不同";
    /** 所有假的敏感值與使用者輸入值都含此字串；任何 log 都不得出現 */
    private static final String SECRET = "FAKESECRET";
    /** 通過驗證的 Token，讓請求能到達被測的錯誤路徑；同樣不得出現在 log */
    private static final String TOKEN = TestTokens.valid();
    private static final Pattern LOG_LINE_START = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T.*");

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @ParameterizedTest(name = "{0} {1} -> {2}")
    @CsvSource({
            "GET,    /no-such-path,            404, 路徑不存在",
            "DELETE, /test/param,              405, 此路徑不支援該請求方法",
            "GET,    /test/param,              400, 缺少必填參數 number",
            "GET,    /test/auth/unauthorized,  401, 未通過身分驗證",
            "GET,    /test/auth/forbidden,     403, 權限不足",
    })
    void frameworkAndFilterErrors_areLoggedOnceAsWarn(
            String method, String path, int status, String reason, CapturedOutput output) throws Exception {
        Result result = send(output, method, path, null, null);

        assertThat(result.status()).isEqualTo(status);
        assertSingleRecord(result, "WARN", method + " " + path + " -> " + status + "：" + reason);
    }

    @Test
    void unsupportedMediaType_isLoggedWithoutContentType(CapturedOutput output) throws Exception {
        Result result = send(output, "POST", "/test/articles", "text/" + SECRET, SECRET);

        assertThat(result.status()).isEqualTo(415);
        assertSingleRecord(result, "WARN", "POST /test/articles -> 415：不支援的 Content-Type");
    }

    @Test
    void queryStringAndHeaders_areNeverLogged(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/no-such-path?api_key=" + SECRET, null, null);

        assertThat(result.status()).isEqualTo(404);
        assertSingleRecord(result, "WARN", "GET /no-such-path -> 404：路徑不存在");
    }

    /** 含分號參數的路徑由 Spring Security 的 HttpFirewall 以 400 拒絕，紀錄仍不得含參數內容。 */
    @Test
    void pathParameters_areRejectedAndNeverLogged(CapturedOutput output) throws Exception {
        Result result = send(output, "GET",
                "/no-such-path;jsessionid=" + SECRET + "?access_token=" + SECRET, null, null);

        assertThat(result.status()).isEqualTo(400);
        assertSingleRecord(result, "WARN", "GET /no-such-path -> 400：請求不合法");
    }

    @Test
    void successResponses_writeNoErrorRecord(CapturedOutput output) throws Exception {
        int start = output.getAll().length();

        assertThat(send(output, "GET", "/test/param?number=5", null, null, false).status()).isEqualTo(200);
        assertThat(send(output, "GET", "/actuator/health", null, null, false).status()).isEqualTo(200);
        // 以一個錯誤請求作為界線：單一工作執行緒，它的紀錄出現時前面的請求都已處理完
        Result boundary = send(output, "GET", "/no-such-path", null, null);

        assertThat(output.getAll().substring(start).lines().filter(line -> line.contains("ErrorLogValve")))
                .singleElement()
                .satisfies(line -> assertThat(line).contains("[" + boundary.id() + "]"));
    }

    @Test
    void validationFailureWithoutAdvice_logsFieldAndRuleButNotValue(CapturedOutput output) throws Exception {
        Result result = send(output, "POST", "/test/articles", JSON,
                "{\"title\":\"" + SECRET + "\",\"tags\":{\"" + SECRET + "\":\"\"}}");

        assertThat(result.status()).isEqualTo(400);
        assertThat(result.records()).singleElement().satisfies(line -> assertThat(line)
                .contains("POST /test/articles -> 400：欄位驗證失敗：")
                .contains("title 違反 Size", "tags[*] 違反 NotBlank"));
        assertSingleWarnOrError(result);
        assertThat(result.log()).doesNotContain(SECRET, TOKEN);
    }

    @Test
    void typeConversionFailure_doesNotLogValue(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/test/param?number=" + SECRET, null, null);

        assertThat(result.status()).isEqualTo(400);
        assertSingleRecord(result, "WARN", "GET /test/param -> 400：參數 number 格式不正確");
    }

    @Test
    void malformedJson_doesNotLogBody(CapturedOutput output) throws Exception {
        Result result = send(output, "POST", "/test/articles", JSON, "{\"title\": " + SECRET + "}");

        assertThat(result.status()).isEqualTo(400);
        assertSingleRecord(result, "WARN", "POST /test/articles -> 400：請求內容缺漏或無法解析");
    }

    @Test
    void uncaughtException_logsStackAndCauseChainWithoutMessages(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/test/boom", null, null);

        assertThat(result.status()).isEqualTo(500);
        assertThat(result.records()).singleElement().satisfies(line -> assertThat(line)
                .contains("ERROR [" + result.id() + "]")
                .contains("GET /test/boom -> 500：伺服器內部錯誤；例外類型 java.lang.RuntimeException"));
        assertThat(result.log())
                .contains("\tat " + TestController.class.getName() + ".boom(ErrorLogTest.java:")
                .contains("Caused by: java.lang.IllegalArgumentException")
                .doesNotContain(SECRET, "Servlet.service()", COMMITTED_NOTE);
        assertSingleWarnOrError(result);
    }

    @Test
    void ownException_keepsMessage(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/test/own-error", null, null);

        assertThat(result.status()).isEqualTo(500);
        assertThat(result.log())
                .contains("GET /test/own-error -> 500：本系統定義的訊息；例外類型 " + OwnException.class.getName())
                .contains(OwnException.class.getName() + ": 本系統定義的訊息");
        assertSingleWarnOrError(result);
    }

    /** 資料庫錯誤訊息含欄位值：Hibernate 與 Tomcat 都不得寫出，仍須能由堆疊與 SQL 代碼查錯。 */
    @Test
    void databaseError_doesNotLeakColumnValue(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/test/sql-error", null, null);

        assertThat(result.status()).isEqualTo(500);
        assertThat(result.log())
                .contains("-> 500：伺服器內部錯誤 [SQLState=22001, errorCode=22001]")
                .contains("例外類型 org.springframework.dao.DataIntegrityViolationException")
                .contains("Caused by: org.hibernate.exception.DataException")
                .doesNotContain(SECRET, "Value too long");
        assertSingleWarnOrError(result);
    }

    /** 回應送出後才發生例外時用戶端已收到 200，紀錄的狀態是 Tomcat 事後標的 500，須加註。 */
    @Test
    void exceptionAfterResponseCommitted_isLoggedWithNote(CapturedOutput output) throws Exception {
        int start = output.getAll().length();
        String id = UUID.randomUUID().toString();
        HttpRequest request = HttpRequest
                .newBuilder(URI.create("http://localhost:" + port + "/test/commit-then-boom"))
                .timeout(Duration.ofSeconds(20))
                .header(REQUEST_ID_HEADER, id)
                .header("Authorization", "Bearer " + TOKEN)
                .build();
        try {
            client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException expected) {
            // Tomcat 中斷尚未完成的回應時，用戶端可能讀取失敗
        }

        String log = awaitText(output, start, "[" + id + "]", "ErrorLogValve");

        assertThat(log)
                .contains("GET /test/commit-then-boom -> 500：伺服器內部錯誤（" + COMMITTED_NOTE + "）")
                .contains("例外類型 java.lang.IllegalStateException", "\tat ")
                .doesNotContain(SECRET);
    }

    /** Tomcat 解析請求時就拒絕的請求：同樣要有帶回應中 request id 的紀錄，且任何 logger 都不寫原始內容。 */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GET /a<b?token=FAKESECRET HTTP/1.1 | Accept: */*",
            "GET /ok HTTP/1.1                   | Authorization Bearer FAKESECRET",
    })
    void requestRejectedByConnector_isLoggedWithoutRawContent(
            String requestLine, String header, CapturedOutput output) throws Exception {
        int start = output.getAll().length();

        String response;
        try (Socket socket = new Socket("localhost", port)) {
            socket.getOutputStream().write((requestLine + "\r\nHost: localhost\r\n" + header
                    + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        }

        assertThat(response).startsWith("HTTP/1.1 400");
        Matcher requestId = Pattern.compile("(?im)^X-Request-Id: *(\\S+)").matcher(response);
        assertThat(requestId.find()).isTrue();
        String log = awaitText(output, start, "ErrorLogValve");
        assertThat(log.lines().filter(line -> line.contains("ErrorLogValve")))
                .singleElement()
                .satisfies(line -> assertThat(line)
                        .contains(" WARN [" + requestId.group(1) + "] ", "-> 400：請求不合法"));
        assertThat(log).doesNotContain(SECRET);
    }

    /** /error 在 error dispatch 內無法以 XML 回應時會再丟 406 例外，不可蓋掉原始例外。 */
    @ParameterizedTest(name = "Accept: text/xml {0} -> {1}")
    @CsvSource({
            "/test/xml/no-such-path,  404, 路徑不存在",
            "/test/xml/param,         400, 缺少必填參數 number",
            // 原本就是 406 的請求仍記 406 的原因
            "/test/xml/json-only,     406, 無法提供要求的回應格式",
            "/test/xml/unauthorized,  401, 未通過身分驗證",
    })
    void errorDispatchFailure_doesNotReplaceOriginalReason(
            String path, int status, String reason, CapturedOutput output) throws Exception {
        Result result = send(output, "GET", path, null, null);

        assertThat(result.status()).isEqualTo(status);
        assertSingleRecord(result, "WARN", "GET " + path + " -> " + status + "：" + reason);
    }

    @Test
    void errorDispatchFailure_doesNotReplaceOriginalServerError(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/test/xml/response-status-500", null, null);

        assertThat(result.status()).isEqualTo(500);
        assertThat(result.records()).singleElement().satisfies(line -> assertThat(line)
                .contains("GET /test/xml/response-status-500 -> 500：伺服器內部錯誤"
                        + "；例外類型 org.springframework.web.server.ResponseStatusException"));
        assertThat(result.log())
                .contains("\tat " + TestController.class.getName() + ".responseStatus500(ErrorLogTest.java:")
                .contains("Caused by: java.lang.IllegalArgumentException")
                .doesNotContain("HttpMediaTypeNotAcceptableException", SECRET, COMMITTED_NOTE);
        assertSingleWarnOrError(result);
    }

    /** 唯一一行 WARN／ERROR（不分 logger），內容完全符合，且沒有任何敏感值。 */
    private static void assertSingleRecord(Result result, String level, String message) {
        assertThat(result.records()).singleElement().satisfies(line -> assertThat(line)
                .contains(" " + level + " [" + result.id() + "] ")
                .endsWith(" : " + message));
        assertSingleWarnOrError(result);
        assertThat(result.log()).doesNotContain(SECRET, TOKEN);
    }

    private static void assertSingleWarnOrError(Result result) {
        assertThat(result.log().lines()
                .filter(line -> LOG_LINE_START.matcher(line).matches())
                .filter(line -> line.contains(" WARN [") || line.contains(" ERROR [")))
                .singleElement()
                .satisfies(line -> assertThat(line).contains("ErrorLogValve", "[" + result.id() + "]"));
    }

    /** @param log 送出請求之後的全部輸出；records 為其中屬於本請求的錯誤紀錄行 */
    private record Result(int status, String id, String log) {

        List<String> records() {
            return log.lines()
                    .filter(line -> line.contains("ErrorLogValve") && line.contains("[" + id + "]"))
                    .toList();
        }
    }

    private Result send(CapturedOutput output, String method, String path, String contentType, String body)
            throws Exception {
        return send(output, method, path, contentType, body, true);
    }

    private Result send(CapturedOutput output, String method, String path, String contentType, String body,
                        boolean awaitRecord) throws Exception {
        int start = output.getAll().length();
        String id = UUID.randomUUID().toString();
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header(REQUEST_ID_HEADER, id)
                .header("Authorization", "Bearer " + TOKEN)
                .header("X-Api-Key", SECRET)
                .header("Accept", path.startsWith(XML_PREFIX) ? "text/xml" : "*/*")
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (contentType != null) {
            builder.header("Content-Type", contentType);
        }

        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());

        assertThat(response.headers().allValues(REQUEST_ID_HEADER)).containsExactly(id);
        // 紀錄在回應送出之後才寫入，需要等待
        String log = awaitRecord ? awaitText(output, start, "[" + id + "]", "ErrorLogValve") : "";
        return new Result(response.statusCode(), id, log);
    }

    private static String awaitText(CapturedOutput output, int start, String... lineParts)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            String log = output.getAll().substring(start);
            if (log.lines().anyMatch(line -> List.of(lineParts).stream().allMatch(line::contains))) {
                // 重複的紀錄若存在會緊接著寫出，稍等再取一次
                Thread.sleep(100);
                return output.getAll().substring(start);
            }
            Thread.sleep(20);
        }
        throw new AssertionError("沒有出現錯誤紀錄，實際輸出：\n" + output.getAll().substring(start));
    }

    record ArticleForm(@Size(max = 5) String title, Map<String, @NotBlank String> tags) {
    }

    static class OwnException extends IllegalStateException implements SafeLogMessage {

        OwnException(String message) {
            super(message);
        }
    }

    @RestController
    static class TestController {

        @Autowired
        private ArticleRepository articleRepository;

        @GetMapping({"/test/param", "/test/xml/param"})
        String param(@RequestParam("number") int number) {
            return "ok";
        }

        @PostMapping("/test/articles")
        String create(@Valid @RequestBody ArticleForm form) {
            return "ok";
        }

        @GetMapping("/test/xml/json-only")
        Map<String, String> jsonOnly() {
            return Map.of("result", "ok");
        }

        @GetMapping("/test/xml/response-status-500")
        String responseStatus500() {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, SECRET,
                    new IllegalArgumentException(SECRET));
        }

        @GetMapping("/test/commit-then-boom")
        void commitThenBoom(HttpServletResponse response) throws IOException {
            response.getOutputStream().write("partial".getBytes(StandardCharsets.US_ASCII));
            response.flushBuffer();
            throw new IllegalStateException(SECRET);
        }

        @GetMapping("/test/boom")
        String boom() {
            throw new RuntimeException("password=" + SECRET,
                    new IllegalArgumentException("Bearer " + SECRET + "\n" + SECRET));
        }

        @GetMapping("/test/own-error")
        String ownError() {
            throw new OwnException("本系統定義的訊息");
        }

        @GetMapping("/test/sql-error")
        String sqlError() {
            Article article = new Article();
            article.setTitle(SECRET.repeat(30));
            article.setContent("content");
            articleRepository.saveAndFlush(article);
            return "ok";
        }
    }

    /** 模擬驗證層：不經 DispatcherServlet 直接回應。 */
    @TestConfiguration(proxyBeanMethods = false)
    static class AuthFilterConfig {

        @Bean
        FilterRegistrationBean<Filter> fakeAuthFilter() {
            Filter filter = (request, response, chain) -> {
                String path = ((HttpServletRequest) request).getRequestURI();
                HttpServletResponse http = (HttpServletResponse) response;
                if (path.endsWith("/unauthorized")) {
                    http.sendError(401, "invalid token " + SECRET);
                } else if (path.endsWith("/forbidden")) {
                    http.setStatus(403);
                } else {
                    chain.doFilter(request, response);
                }
            };
            FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
            registration.addUrlPatterns("/test/auth/*", "/test/xml/unauthorized");
            return registration;
        }
    }
}

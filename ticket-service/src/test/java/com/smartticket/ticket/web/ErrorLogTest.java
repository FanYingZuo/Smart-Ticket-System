package com.smartticket.ticket.web;

import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.exception.TicketDataInconsistencyException;
import com.smartticket.ticket.repository.TicketRepository;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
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
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import com.smartticket.ticket.security.TestTokens;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 錯誤紀錄（architecture.md 4.2）。斷言針對整個 console 輸出（涵蓋所有 logger），
 * 並使用真實內嵌 Tomcat。單一工作執行緒：下一個請求開始處理時，前一個請求的紀錄必定已寫完。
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

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSource dataSource;

    @ParameterizedTest(name = "{0} {1} -> {2}")
    @CsvSource({
            "GET,    /no-such-path,                 404, 路徑不存在",
            "GET,    /api/tickets/1/transition,     405, 此路徑不支援該請求方法",
            "DELETE, /test/param,                   405, 此路徑不支援該請求方法",
            "GET,    /test/param,                   400, 缺少必填參數 number",
            "GET,    /test/auth/unauthorized,       401, 未通過身分驗證",
            "GET,    /test/auth/forbidden,          403, 權限不足",
            "GET,    /test/response-status,         400, 請求不合法",
            "GET,    /test/async-complete,          409, 請求被拒絕",
    })
    void frameworkAndFilterErrors_areLoggedOnceAsWarn(
            String method, String path, int status, String reason, CapturedOutput output) throws Exception {
        Result result = send(output, method, path, null, null);

        assertThat(result.status()).isEqualTo(status);
        assertSingleRecord(result, "WARN", method + " " + path + " -> " + status + "：" + reason);
    }

    @Test
    void unsupportedMediaType_isLoggedWithoutContentType(CapturedOutput output) throws Exception {
        Result result = send(output, "PUT", "/api/tickets/1/transition",
                "text/" + SECRET, SECRET);

        assertThat(result.status()).isEqualTo(415);
        assertSingleRecord(result, "WARN", "PUT /api/tickets/1/transition -> 415：不支援的 Content-Type");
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
                "/no-such-path;jsessionid=" + SECRET + "/x%3Bk=" + SECRET + "?access_token=" + SECRET,
                null, null);

        assertThat(result.status()).isEqualTo(400);
        assertSingleRecord(result, "WARN", "GET /no-such-path/x -> 400：請求不合法");
    }

    @Test
    void encodedLineBreakInPath_staysEncoded(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/a%0D%0Ab", null, null);

        assertThat(result.status()).isEqualTo(400);
        assertSingleRecord(result, "WARN", "GET /a%0D%0Ab -> 400：請求不合法");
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
    void businessNotFound_logsCodeAndOwnMessage(CapturedOutput output) throws Exception {
        Result result = send(output, "PUT", "/api/tickets/999999/transition", JSON,
                "{\"toStatus\":\"ASSIGNED\",\"reason\":\"" + SECRET + "\"}");

        assertThat(result.status()).isEqualTo(404);
        assertSingleRecord(result, "WARN",
                "PUT /api/tickets/999999/transition -> 404 TICKET_NOT_FOUND：找不到工單 999999");
    }

    @Test
    void illegalTransition_logsCodeAndOwnMessage(CapturedOutput output) throws Exception {
        Long id = ticketIn(TicketStatus.CLOSED);

        Result result = send(output, "PUT", "/api/tickets/" + id + "/transition", JSON,
                "{\"toStatus\":\"ASSIGNED\"}");

        assertThat(result.status()).isEqualTo(409);
        assertSingleRecord(result, "WARN", "PUT /api/tickets/" + id
                + "/transition -> 409 INVALID_STATUS_TRANSITION：不允許的狀態轉移：CLOSED -> ASSIGNED");
    }

    /** 經 @RestControllerAdvice 回應的 403（業務權限），同樣只寫一行並帶錯誤碼。 */
    @Test
    void permissionDenied_logsCodeAndOwnMessageOnce(CapturedOutput output) throws Exception {
        Long id = ticketIn(TicketStatus.OPEN);

        Result result = send(output, "PUT", "/api/tickets/" + id + "/transition", JSON,
                "{\"toStatus\":\"ASSIGNED\",\"reason\":\"" + SECRET + "\"}");

        assertThat(result.status()).isEqualTo(403);
        assertSingleRecord(result, "WARN", "PUT /api/tickets/" + id
                + "/transition -> 403 FORBIDDEN：OPEN -> ASSIGNED 是系統動作，不能經 API 執行");
    }

    @Test
    void lockConflict_keepsSqlCodesWithoutSqlText(CapturedOutput output) throws Exception {
        Long id = ticketIn(TicketStatus.RESOLVED);

        Result result;
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (PreparedStatement lock =
                         blocker.prepareStatement("SELECT id FROM tickets WHERE id = ? FOR UPDATE")) {
                lock.setLong(1, id);
                lock.executeQuery();
                result = send(output, "PUT", "/api/tickets/" + id + "/transition", JSON,
                        "{\"toStatus\":\"CLOSED\"}");
            } finally {
                blocker.rollback();
                blocker.setAutoCommit(true);
            }
        }

        assertThat(result.status()).isEqualTo(409);
        // 其他背景 log（例如連線池）可能帶同一個 id，因此只檢查錯誤紀錄本身
        assertThat(result.records()).singleElement().satisfies(line -> assertThat(line)
                .contains("WARN [" + result.id() + "]", "409 CONCURRENT_MODIFICATION：工單同時被其他操作更新")
                .contains("[SQLState=HYT00, errorCode=50200]"));
        assertThat(result.log()).doesNotContain("SqlExceptionHelper");
    }

    @Test
    void validationFailure_logsFieldAndRuleButNotValue(CapturedOutput output) throws Exception {
        Result result = send(output, "PUT", "/api/tickets/1/transition", JSON,
                "{\"toStatus\":\"" + SECRET + "\",\"reason\":\"" + SECRET.repeat(30) + "\"}");

        assertThat(result.status()).isEqualTo(400);
        assertThat(result.records()).singleElement().satisfies(line -> assertThat(line)
                .contains("PUT /api/tickets/1/transition -> 400 VALIDATION_FAILED：請求內容驗證失敗：")
                .contains("toStatus 違反 Pattern（必須是 OPEN、ASSIGNED、PENDING、RESOLVED、CLOSED 其中之一）")
                .contains("reason 違反 Size（長度不可超過 255 個字元）"));
        assertSingleWarnOrError(result);
        assertThat(result.log()).doesNotContain(SECRET, TOKEN);
    }

    @Test
    void malformedJson_doesNotLogBody(CapturedOutput output) throws Exception {
        Result result = send(output, "PUT", "/api/tickets/1/transition", JSON,
                "{\"toStatus\": " + SECRET + "}");

        assertThat(result.status()).isEqualTo(400);
        assertSingleRecord(result, "WARN",
                "PUT /api/tickets/1/transition -> 400 VALIDATION_FAILED：請求內容缺漏或不是合法的 JSON");
    }

    @Test
    void pathTypeMismatch_logsParameterNameOnly(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/test/param?number=" + SECRET, null, null);

        assertThat(result.status()).isEqualTo(400);
        assertSingleRecord(result, "WARN", "GET /test/param -> 400 VALIDATION_FAILED：請求內容驗證失敗：number 格式不正確");
    }

    @Test
    void mapKeyFromInput_isMaskedAndCannotForgeLogLines(CapturedOutput output) throws Exception {
        Result result = send(output, "POST", "/test/labels", JSON,
                "{\"labels\":{\"a]b\\r\\n" + SECRET + "\":\"\"}}");

        assertThat(result.status()).isEqualTo(400);
        assertThat(result.records()).singleElement()
                .satisfies(line -> assertThat(line).contains("labels[*] 違反 NotBlank"));
        assertSingleWarnOrError(result);
        assertThat(result.log()).doesNotContain(SECRET, TOKEN);
    }

    @Test
    void methodParameterValidation_logsParameterAndRule(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/test/min?size=-98765", null, null);

        assertThat(result.status()).isEqualTo(400);
        assertSingleRecord(result, "WARN", "GET /test/min -> 400：參數驗證失敗：size 違反 Min");
        assertThat(result.log()).doesNotContain("98765");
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
                .contains("Suppressed: java.lang.UnsupportedOperationException")
                .doesNotContain(SECRET, "Servlet.service()", COMMITTED_NOTE);
        assertSingleWarnOrError(result);
    }

    @Test
    void exceptionThrownByFilter_isLoggedWithStack(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/test/auth/boom", null, null);

        assertThat(result.status()).isEqualTo(500);
        assertThat(result.log())
                .contains("GET /test/auth/boom -> 500：伺服器內部錯誤；例外類型 java.lang.IllegalStateException")
                .contains("\tat " + AuthFilterConfig.class.getName())
                .doesNotContain(SECRET);
        assertSingleWarnOrError(result);
    }

    @Test
    void asyncException_isLoggedOnce(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/test/async-boom", null, null);

        assertThat(result.status()).isEqualTo(500);
        assertThat(result.records()).singleElement()
                .satisfies(line -> assertThat(line).contains("GET /test/async-boom -> 500："));
        assertThat(result.log()).contains("\tat ").doesNotContain(SECRET);
        assertSingleWarnOrError(result);
    }

    @Test
    void sendErrorWithoutException_isLoggedWithoutStack(CapturedOutput output) throws Exception {
        Result result = send(output, "GET", "/test/send-500", null, null);

        assertThat(result.status()).isEqualTo(500);
        assertSingleRecord(result, "ERROR", "GET /test/send-500 -> 500：伺服器內部錯誤");
        assertThat(result.log()).doesNotContain("\tat ");
    }

    /** 回應送出後才發生例外時用戶端已收到 200（Tomcat 事後標為 500），容器 log 關閉後仍必須查得到。 */
    @Test
    void exceptionAfterResponseCommitted_isStillLogged(CapturedOutput output) throws Exception {
        int start = output.getAll().length();
        String id = UUID.randomUUID().toString();
        try {
            client.send(request("GET", "/test/commit-then-boom", null, null, id),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException expected) {
            // Tomcat 中斷尚未完成的回應時，用戶端可能讀取失敗
        }

        String log = awaitRecord(output, start, id);

        assertThat(log)
                .contains("GET /test/commit-then-boom -> 500：伺服器內部錯誤（" + COMMITTED_NOTE + "）")
                .contains("例外類型 java.lang.IllegalStateException", "\tat ")
                .doesNotContain(SECRET);
        assertThat(linesWith(log, id)).filteredOn(line -> line.contains(" ERROR [")).hasSize(1);
    }

    @Test
    void ownDataInconsistencyException_keepsMessage(CapturedOutput output) throws Exception {
        Long id = ticketIn(TicketStatus.PENDING);

        Result result = send(output, "PUT", "/api/tickets/" + id + "/transition", JSON,
                "{\"toStatus\":\"ASSIGNED\"}");

        assertThat(result.status()).isEqualTo(500);
        String message = "工單 " + id + " 為 PENDING，但沒有未結束的停表紀錄";
        assertThat(result.records()).singleElement().satisfies(line -> assertThat(line)
                .contains("-> 500：" + message + "；例外類型 " + TicketDataInconsistencyException.class.getName()));
        assertThat(result.log())
                .contains(TicketDataInconsistencyException.class.getName() + ": " + message)
                .contains("\tat com.smartticket.ticket.service.TicketTransitionService.applyPause");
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
                .containsPattern("Caused by: org\\.h2\\.jdbc\\.\\w+ \\[SQLState=22001, errorCode=22001]")
                .doesNotContain(SECRET, "Value too long");
        assertSingleWarnOrError(result);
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
        String log = awaitText(output, start, "ErrorLogValve");
        Matcher header400 = Pattern.compile("(?im)^X-Request-Id: *(\\S+)").matcher(response);
        assertThat(header400.find()).isTrue();
        assertThat(log.lines().filter(line -> line.contains("ErrorLogValve")))
                .singleElement()
                .satisfies(line -> assertThat(line)
                        .contains(" WARN [" + header400.group(1) + "] ", "-> 400：請求不合法"));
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

    private static List<String> linesWith(String log, String text) {
        return log.lines().filter(line -> line.contains(text)).toList();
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

        HttpResponse<String> response = client.send(
                request(method, path, contentType, body, id), HttpResponse.BodyHandlers.ofString());

        assertThat(response.headers().allValues(REQUEST_ID_HEADER)).containsExactly(id);
        String log = awaitRecord ? awaitRecord(output, start, id) : "";
        return new Result(response.statusCode(), id, log);
    }

    private HttpRequest request(String method, String path, String contentType, String body, String id) {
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
        return builder.build();
    }

    /** 紀錄在回應送出之後才寫入，需要等待。 */
    private static String awaitRecord(CapturedOutput output, int start, String id) throws InterruptedException {
        return awaitText(output, start, "[" + id + "]", "ErrorLogValve");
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

    private Long ticketIn(TicketStatus status) {
        Ticket ticket = new Ticket();
        ticket.setTitle("錯誤紀錄測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId(TestTokens.SUBJECT);
        ticket.setAssigneeId(TestTokens.ENGINEER_ID);
        ticket.setStatus(status);
        Long id = ticketRepository.save(ticket).getId();
        jdbcTemplate.update("DELETE FROM pause_histories WHERE ticket_id = ?", id);
        return id;
    }

    record Labels(Map<String, @NotBlank String> labels, @Size(max = 5) String note) {
    }

    @RestController
    static class TestController {

        @Autowired
        private TicketRepository ticketRepository;

        @GetMapping({"/test/param", "/test/xml/param"})
        String param(@RequestParam("number") int number) {
            return "ok";
        }

        @GetMapping("/test/min")
        String min(@RequestParam("size") @Min(1) int size) {
            return "ok";
        }

        @PostMapping("/test/labels")
        String labels(@Valid @RequestBody Labels labels) {
            return "ok";
        }

        @GetMapping("/test/response-status")
        String responseStatus() {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, SECRET);
        }

        @GetMapping("/test/send-500")
        void send500(HttpServletResponse response) throws IOException {
            response.sendError(500, SECRET);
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

        @GetMapping("/test/boom")
        String boom() {
            RuntimeException failure = new RuntimeException("password=" + SECRET,
                    new IllegalArgumentException("Bearer " + SECRET + "\n" + SECRET));
            failure.addSuppressed(new UnsupportedOperationException(SECRET));
            throw failure;
        }

        @GetMapping("/test/async-boom")
        Callable<String> asyncBoom() {
            return () -> {
                throw new IllegalStateException(SECRET);
            };
        }

        @GetMapping("/test/async-complete")
        void asyncComplete(HttpServletRequest request) {
            AsyncContext context = request.startAsync();
            context.start(() -> {
                ((HttpServletResponse) context.getResponse()).setStatus(409);
                context.complete();
            });
        }

        @GetMapping("/test/commit-then-boom")
        void commitThenBoom(HttpServletResponse response) throws IOException {
            response.getOutputStream().write("partial".getBytes(StandardCharsets.US_ASCII));
            response.flushBuffer();
            throw new IllegalStateException(SECRET);
        }

        @GetMapping("/test/sql-error")
        ResponseEntity<Void> sqlError() {
            Ticket ticket = new Ticket();
            ticket.setTitle(SECRET.repeat(30));
            ticket.setPriority(Priority.P2);
            ticket.setRequesterId(TestTokens.SUBJECT);
            ticket.setAssigneeId(TestTokens.ENGINEER_ID);
            ticketRepository.saveAndFlush(ticket);
            return ResponseEntity.ok().build();
        }
    }

    /** 模擬驗證層：不經 DispatcherServlet 與 @RestControllerAdvice 直接回應。 */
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
                } else if (path.endsWith("/boom")) {
                    throw new IllegalStateException("token " + SECRET);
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

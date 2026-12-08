package com.smartticket.ticket.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import com.smartticket.ticket.security.TestTokens;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** 使用真實內嵌 Tomcat，連同 X-Request-Id（architecture.md 4.2）一起驗證。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TicketTransitionApiTest {

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    private static final String REQUEST_ID_HEADER = "X-Request-Id";

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanUp() {
        ticketRepository.deleteAll();
    }

    @Test
    void success_returnsTicketDtoAndRecordsPreferredUsername() throws Exception {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        // 將轉移前的 updated_at 固定在過去，比較結果不受時鐘解析度影響。
        // 必須用 JDBC 寫入，經由 Entity 儲存會被 Auditing 的 @LastModifiedDate 覆寫
        LocalDateTime previousUpdatedAt = LocalDateTime.of(2020, 1, 1, 0, 0);
        jdbcTemplate.update("UPDATE tickets SET updated_at = ? WHERE id = ?", previousUpdatedAt, id);
        assertThat(updatedAtOf(id)).isEqualTo(previousUpdatedAt);

        // 呼叫端自帶的操作者欄位不得生效
        HttpResponse<String> response = put(id,
                "{\"toStatus\":\"PENDING\",\"reason\":\"等待回覆\",\"changedBy\":\"someone\"}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues(REQUEST_ID_HEADER)).containsExactly("api-test-1");
        JsonNode body = json(response);
        LocalDateTime responseUpdatedAt = LocalDateTime.parse(body.get("updatedAt").asText());
        assertThat(responseUpdatedAt).isAfter(previousUpdatedAt);
        // 資料庫只保存到微秒（寫入時進位），回應可能帶更高精度，因此容許 1 微秒誤差
        assertThat(responseUpdatedAt).isCloseTo(updatedAtOf(id), within(1, ChronoUnit.MICROS));
        assertThat(body.get("id").asLong()).isEqualTo(id);
        assertThat(body.get("status").asText()).isEqualTo("PENDING");
        assertThat(body.get("title").asText()).isEqualTo("測試工單");
        assertThat(body.has("version")).isFalse();
        assertThat(body.has("statusTransitions")).isFalse();
        assertThat(body.has("pauseHistories")).isFalse();
        assertThat(histories(id)).singleElement().satisfies(history -> {
            assertThat(history.getFromStatus()).isEqualTo(TicketStatus.ASSIGNED);
            assertThat(history.getToStatus()).isEqualTo(TicketStatus.PENDING);
            assertThat(history.getChangedBy()).isEqualTo(TestTokens.USERNAME);
            assertThat(history.getReason()).isEqualTo("等待回覆");
            assertThat(history.getChangedAt()).isNotNull();
        });
    }

    @Test
    void reasonOfExactly255Characters_isAccepted() throws Exception {
        Long id = ticketIn(TicketStatus.ASSIGNED);

        HttpResponse<String> response = put(id,
                "{\"toStatus\":\"PENDING\",\"reason\":\"" + "字".repeat(255) + "\"}");

        assertThat(response.statusCode()).isEqualTo(200);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({"CLOSED,ASSIGNED", "OPEN,RESOLVED", "ASSIGNED,ASSIGNED"})
    void illegalTransition_returns409(TicketStatus from, TicketStatus to) throws Exception {
        Long id = ticketIn(from);

        HttpResponse<String> response = put(id, "{\"toStatus\":\"" + to + "\"}");

        assertError(response, 409, "INVALID_STATUS_TRANSITION");
        assertUnchanged(id, from, 0);
    }

    @Test
    void expiredReopen_returns409() throws Exception {
        Long id = ticketIn(TicketStatus.RESOLVED);
        StatusTransition resolved = new StatusTransition();
        resolved.setTicket(ticketRepository.getReferenceById(id));
        resolved.setFromStatus(TicketStatus.ASSIGNED);
        resolved.setToStatus(TicketStatus.RESOLVED);
        resolved.setChangedBy("seed");
        resolved.setChangedAt(BusinessTimeZone.now().minusHours(169));
        statusTransitionRepository.save(resolved);

        HttpResponse<String> response = put(id, "{\"toStatus\":\"ASSIGNED\"}");

        assertError(response, 409, "REOPEN_WINDOW_EXPIRED");
        assertUnchanged(id, TicketStatus.RESOLVED, 1);
    }

    @Test
    void unknownTicket_returns404() throws Exception {
        HttpResponse<String> response = put(999_999L, "{\"toStatus\":\"ASSIGNED\"}");

        assertError(response, 404, "TICKET_NOT_FOUND");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "{\"reason\":\"缺 toStatus\"}",
            "{\"toStatus\":null}",
            "{\"toStatus\":\"\"}",
            "{\"toStatus\":\"REOPENED\"}",
            "{\"toStatus\":\"assigned\"}",
            // 不可把數字當成 enum 序號
            "{\"toStatus\":1}"})
    void invalidToStatus_returns400WithFieldError(String requestBody) throws Exception {
        Long id = ticketIn(TicketStatus.OPEN);

        HttpResponse<String> response = put(id, requestBody);

        JsonNode body = assertError(response, 400, "VALIDATION_FAILED");
        assertThat(body.get("fieldErrors").get("toStatus").asText()).isNotBlank();
        assertUnchanged(id, TicketStatus.OPEN, 0);
    }

    @Test
    void tooLongReason_returns400WithFieldError() throws Exception {
        Long id = ticketIn(TicketStatus.OPEN);

        HttpResponse<String> response = put(id,
                "{\"toStatus\":\"ASSIGNED\",\"reason\":\"" + "a".repeat(256) + "\"}");

        JsonNode body = assertError(response, 400, "VALIDATION_FAILED");
        assertThat(body.get("fieldErrors").get("reason").asText()).isNotBlank();
        assertThat(body.get("fieldErrors").has("toStatus")).isFalse();
        assertUnchanged(id, TicketStatus.OPEN, 0);
    }

    @Test
    void multipleInvalidFields_areAllReported() throws Exception {
        HttpResponse<String> response = put(ticketIn(TicketStatus.OPEN),
                "{\"reason\":\"" + "a".repeat(256) + "\"}");

        JsonNode body = assertError(response, 400, "VALIDATION_FAILED");
        assertThat(body.get("fieldErrors").has("toStatus")).isTrue();
        assertThat(body.get("fieldErrors").has("reason")).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "null",
            "not-json",
            "{\"toStatus\":\"ASSIGNED\"",
            "[]",
            "{\"toStatus\":{}}"})
    void unreadableBody_returns400(String requestBody) throws Exception {
        Long id = ticketIn(TicketStatus.OPEN);

        HttpResponse<String> response = put(id, requestBody);

        assertError(response, 400, "VALIDATION_FAILED");
        assertUnchanged(id, TicketStatus.OPEN, 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "1.5", "99999999999999999999"})
    void nonNumericPathId_returns400WithFieldError(String id) throws Exception {
        HttpResponse<String> response = put(id, "{\"toStatus\":\"ASSIGNED\"}");

        JsonNode body = assertError(response, 400, "VALIDATION_FAILED");
        assertThat(body.get("fieldErrors").get("id").asText()).isNotBlank();
    }

    /** 本服務沒有上傳端點，multipart 與其他不支援的 Content-Type 一樣回 415，且與工單是否存在無關。 */
    @ParameterizedTest
    @ValueSource(strings = {"multipart/form-data", "multipart/form-data; boundary=x", "text/plain"})
    void unsupportedContentType_returns415WithoutChanges(String contentType) throws Exception {
        Long id = ticketIn(TicketStatus.ASSIGNED);

        // 超過框架預設單檔 1MB 上限的 multipart part
        String large = "--x\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.txt\"\r\n\r\n"
                + "a".repeat(1_100_000) + "\r\n--x--\r\n";

        for (Object target : List.of(id, 999_999L)) {
            for (String body : List.of("abc", large)) {
                assertThat(put(target, body, contentType, "*/*").statusCode()).isEqualTo(415);
            }
        }
        assertUnchanged(id, TicketStatus.ASSIGNED, 0);
    }

    /** 用戶端不接受 JSON 時，錯誤回應仍為 9.3 格式的 JSON。 */
    @Test
    void errorResponse_isJsonWhenClientAcceptsOnlyXml() throws Exception {
        HttpResponse<String> response =
                put(999_999L, "{\"toStatus\":\"ASSIGNED\"}", "application/json", "application/xml");

        assertError(response, 404, "TICKET_NOT_FOUND");
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                value -> assertThat(value).startsWith("application/json"));
    }

    /** 檢查 9.3 的格式與 4.2 的 request id，回傳解析後的 body 供進一步檢查。 */
    private JsonNode assertError(HttpResponse<String> response, int status, String code)
            throws IOException {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().allValues(REQUEST_ID_HEADER)).containsExactly("api-test-1");
        JsonNode body = json(response);
        assertThat(body.get("code").asText()).isEqualTo(code);
        assertThat(body.get("message").asText()).isNotBlank();
        List<String> fields = new ArrayList<>();
        body.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).contains("code", "message").isSubsetOf("code", "message", "fieldErrors");
        return body;
    }

    private void assertUnchanged(Long id, TicketStatus status, int historyCount) {
        assertThat(ticketRepository.findById(id).orElseThrow().getStatus()).isEqualTo(status);
        assertThat(histories(id)).hasSize(historyCount);
    }

    private LocalDateTime updatedAtOf(Long id) {
        return ticketRepository.findById(id).orElseThrow().getUpdatedAt();
    }

    private List<StatusTransition> histories(Long ticketId) {
        return statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(ticketId);
    }

    private Long ticketIn(TicketStatus status) {
        Ticket ticket = new Ticket();
        ticket.setTitle("測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId(TestTokens.SUBJECT);
        ticket.setAssigneeId(TestTokens.ENGINEER_ID);
        ticket.setStatus(status);
        return ticketRepository.save(ticket).getId();
    }

    private JsonNode json(HttpResponse<String> response) throws IOException {
        return objectMapper.readTree(response.body());
    }

    private HttpResponse<String> put(Object id, String requestBody)
            throws IOException, InterruptedException {
        return put(id, requestBody, "application/json", "*/*");
    }

    private HttpResponse<String> put(Object id, String requestBody, String contentType, String accept)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest
                .newBuilder(URI.create("http://localhost:" + port + "/api/tickets/" + id + "/transition"))
                .header("Content-Type", contentType)
                .header("Accept", accept)
                .header("Authorization", TestTokens.bearer())
                .header(REQUEST_ID_HEADER, "api-test-1")
                .PUT(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}

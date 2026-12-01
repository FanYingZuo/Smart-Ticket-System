package com.smartticket.ticket.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.ticket.entity.WorkClosure;
import com.smartticket.ticket.repository.WorkClosureRepository;
import com.smartticket.ticket.security.TestTokens;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** 臨時停班管理 API（architecture.md 4.1、4.2、9.1、9.3），以真實簽章的 Token 走完整條路徑。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class WorkClosureApiTest {

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    private static final String PATH = "/api/work-closures";
    private static final String JSON = "application/json";
    private static final String VALID_BODY =
            "{\"startsAt\":\"2026-12-01T13:00\",\"endsAt\":\"2026-12-01T18:00\",\"reason\":\"颱風停班\"}";

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private WorkClosureRepository repository;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    @AfterEach
    void cleanUp() {
        // 記憶體資料庫由多個測試類別共用，殘留的停班會改變其他測試的 SLA 結果
        repository.deleteAll();
    }

    // ---- 登記 ----

    /** 操作者取自 Token；body 中的操作者與時間欄位一律不採用。 */
    @Test
    void register_returns201WithOperatorFromToken() throws Exception {
        String body = "{\"startsAt\":\"2026-12-01T13:00\",\"endsAt\":\"2026-12-01T18:00:00\","
                + "\"reason\":\"颱風停班\",\"createdBy\":\"forged\",\"cancelledBy\":\"forged\","
                + "\"createdAt\":\"2000-01-01T00:00\",\"id\":999}";

        HttpResponse<String> response = send("POST", PATH, body, admin("boss"));

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode json = objectMapper.readTree(response.body());
        assertThat(fieldNames(json)).containsExactlyInAnyOrder("id", "startsAt", "endsAt", "reason",
                "createdBy", "createdAt", "cancelledBy", "cancelledAt");
        assertThat(json.get("startsAt").asText()).isEqualTo("2026-12-01T13:00:00");
        assertThat(json.get("endsAt").asText()).isEqualTo("2026-12-01T18:00:00");
        assertThat(json.get("reason").asText()).isEqualTo("颱風停班");
        assertThat(json.get("createdBy").asText()).isEqualTo("boss");
        assertThat(json.get("createdAt").asText()).doesNotStartWith("2000");
        assertThat(json.get("cancelledBy").isNull()).isTrue();
        assertThat(json.get("cancelledAt").isNull()).isTrue();
        assertThat(repository.findAll()).singleElement()
                .satisfies(stored -> assertThat(stored.getId()).isEqualTo(json.get("id").asLong()));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            // 過去時段（補登）、跨多天、最小長度、很長的區間
            "2020-01-01T09:00, 2020-01-01T18:00",
            "2026-12-01T13:00, 2026-12-04T12:00",
            "2026-12-01T13:00:00, 2026-12-01T13:00:00.000001",
            "2026-01-01T00:00, 2036-01-01T00:00"})
    void register_acceptsAnyOrderedRange(String startsAt, String endsAt) throws Exception {
        assertThat(send("POST", PATH, body(startsAt, endsAt, "原因"), admin()).statusCode()).isEqualTo(201);
        // 重疊時段也允許
        assertThat(send("POST", PATH, body(startsAt, endsAt, "原因"), admin()).statusCode()).isEqualTo(201);
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    void register_acceptsReasonOf255Characters() throws Exception {
        HttpResponse<String> response = send("POST", PATH,
                body("2026-12-01T13:00", "2026-12-01T18:00", "停".repeat(255)), admin());

        assertThat(response.statusCode()).isEqualTo(201);
    }

    static Stream<Arguments> invalidBodies() {
        String start = "2026-12-01T13:00";
        String end = "2026-12-01T18:00";
        return Stream.of(
                Arguments.of("{}", List.of("startsAt", "endsAt", "reason")),
                Arguments.of("{\"startsAt\":null,\"endsAt\":\"" + end + "\",\"reason\":\"r\"}",
                        List.of("startsAt")),
                Arguments.of(body(start, start, "r"), List.of("endsAt")),
                Arguments.of(body(end, start, "r"), List.of("endsAt")),
                // 只差在資料庫保存不到的精度
                Arguments.of(body("2026-12-01T13:00:00.0000001", "2026-12-01T13:00:00.0000009", "r"),
                        List.of("endsAt")),
                // 不接受時區、偏移量、只有日期、不存在的日期、超出資料庫範圍
                Arguments.of(body(start + "Z", end, "r"), List.of("startsAt")),
                Arguments.of(body(start, end + "+08:00", "r"), List.of("endsAt")),
                Arguments.of(body("2026-12-01", end, "r"), List.of("startsAt")),
                Arguments.of(body("2026-02-30T10:00", end, "r"), List.of("startsAt")),
                Arguments.of(body(start, "+10000-01-01T00:00", "r"), List.of("endsAt")),
                Arguments.of(body("0999-01-01T00:00", end, "r"), List.of("startsAt")),
                Arguments.of(body("", "abc", "r"), List.of("startsAt", "endsAt")),
                Arguments.of(body(start, end, ""), List.of("reason")),
                Arguments.of(body(start, end, "   "), List.of("reason")),
                Arguments.of(body(start, end, "　　"), List.of("reason")),
                Arguments.of(body(start, end, "a".repeat(256)), List.of("reason")));
    }

    @ParameterizedTest
    @MethodSource("invalidBodies")
    void register_invalidField_gets400WithFieldErrors(String body, List<String> fields) throws Exception {
        HttpResponse<String> response = send("POST", PATH, body, admin());

        assertFieldErrors(response, fields);
        assertThat(repository.count()).isZero();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "not-json",
            "[]",
            "{\"startsAt\":{}}"})
    void register_unreadableBody_gets400(String body) throws Exception {
        assertError(send("POST", PATH, body, admin()), 400, "VALIDATION_FAILED");
    }

    // ---- 取消 ----

    @Test
    void cancel_recordsCancellerAndKeepsRow() throws Exception {
        Long id = closure("2026-12-01T13:00", "2026-12-01T18:00");

        HttpResponse<String> response = send("POST", PATH + "/" + id + "/cancel", null, admin("canceller"));

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode json = objectMapper.readTree(response.body());
        assertThat(json.get("cancelledBy").asText()).isEqualTo("canceller");
        assertThat(json.get("cancelledAt").isNull()).isFalse();
        assertThat(json.get("createdBy").asText()).isEqualTo("seed");
        WorkClosure stored = repository.findById(id).orElseThrow();
        assertThat(stored.getCancelledBy()).isEqualTo("canceller");
        assertThat(stored.getCancelledAt()).isNotNull();
    }

    @Test
    void cancelTwice_gets409AndKeepsFirstCanceller() throws Exception {
        Long id = closure("2026-12-01T13:00", "2026-12-01T18:00");
        send("POST", PATH + "/" + id + "/cancel", null, admin("first"));
        LocalDateTime cancelledAt = repository.findById(id).orElseThrow().getCancelledAt();

        HttpResponse<String> response = send("POST", PATH + "/" + id + "/cancel", null, admin("second"));

        assertError(response, 409, "WORK_CLOSURE_ALREADY_CANCELLED");
        WorkClosure stored = repository.findById(id).orElseThrow();
        assertThat(stored.getCancelledBy()).isEqualTo("first");
        assertThat(stored.getCancelledAt()).isEqualTo(cancelledAt);
    }

    /** 同時送出的兩個取消請求只有一個成功（交錯方式固定的案例見 WorkClosureCancelConcurrencyTest）。 */
    @Test
    void parallelCancelRequests_oneSucceedsAndOneGets409() throws Exception {
        for (int round = 0; round < 10; round++) {
            Long id = closure("2026-12-01T13:00", "2026-12-01T18:00");
            List<CompletableFuture<HttpResponse<String>>> requests = Stream.of("alice", "bob")
                    .map(name -> client.sendAsync(
                            request("POST", PATH + "/" + id + "/cancel", null, JSON, admin(name)),
                            HttpResponse.BodyHandlers.ofString()))
                    .toList();

            List<HttpResponse<String>> responses = requests.stream().map(CompletableFuture::join).toList();

            assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
            HttpResponse<String> winner = responses.stream()
                    .filter(response -> response.statusCode() == 200).findFirst().orElseThrow();
            assertThat(repository.findById(id).orElseThrow().getCancelledBy())
                    .isEqualTo(objectMapper.readTree(winner.body()).get("cancelledBy").asText());
        }
    }

    @Test
    void cancelUnknownId_gets404() throws Exception {
        assertError(send("POST", PATH + "/999999/cancel", null, admin()), 404, "WORK_CLOSURE_NOT_FOUND");
    }

    @Test
    void cancelNonNumericId_gets400ForAdmin() throws Exception {
        assertFieldErrors(send("POST", PATH + "/abc/cancel", null, admin()), List.of("id"));
    }

    // ---- 查詢 ----

    @Test
    void list_defaultsTo20PerPageNewestFirst() throws Exception {
        IntStream.range(0, 25).forEach(day -> closure(
                LocalDateTime.parse("2026-12-01T09:00").plusDays(day).toString(),
                LocalDateTime.parse("2026-12-01T10:00").plusDays(day).toString()));

        JsonNode first = list("");

        assertThat(fieldNames(first))
                .containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages");
        assertThat(first.get("page").asInt()).isZero();
        assertThat(first.get("size").asInt()).isEqualTo(20);
        assertThat(first.get("totalElements").asLong()).isEqualTo(25);
        assertThat(first.get("totalPages").asInt()).isEqualTo(2);
        assertThat(starts(first)).hasSize(20).startsWith("2026-12-25T09:00:00", "2026-12-24T09:00:00");

        JsonNode second = list("?page=1");
        assertThat(starts(second)).hasSize(5).endsWith("2026-12-01T09:00:00");

        JsonNode beyond = list("?page=5");
        assertThat(starts(beyond)).isEmpty();
        assertThat(beyond.get("totalElements").asLong()).isEqualTo(25);

        JsonNode all = list("?size=100");
        assertThat(starts(all)).hasSize(25);
        assertThat(all.get("totalPages").asInt()).isEqualTo(1);

        assertThat(starts(list("?size=1&page=" + Integer.MAX_VALUE))).isEmpty();
    }

    @ParameterizedTest(name = "sort={0}")
    @CsvSource(delimiter = '|', value = {
            "startsAt           | 1,2,3",
            "startsAt,asc       | 1,2,3",
            "startsAt,DESC      | 3,2,1",
            "endsAt,desc        | 1,3,2",
            "id,asc             | 2,3,1",
            "id,desc            | 1,3,2",
            "createdAt,asc      | 1,3,2"})
    void list_sortCanBeChanged(String sort, String expectedDays) throws Exception {
        // 建立順序（id）為 2、3、1 日；createdAt 相同，由次要排序 id 遞減決定
        closure("2026-12-02T09:00", "2026-12-02T10:00");
        closure("2026-12-03T09:00", "2026-12-03T11:00");
        closure("2026-12-01T09:00", "2026-12-09T10:00");

        JsonNode page = list("?sort=" + sort);

        assertThat(starts(page)).containsExactlyElementsOf(Arrays.stream(expectedDays.split(","))
                .map(day -> "2026-12-0" + day + "T09:00:00")
                .toList());
    }

    /** 停班 10:00–12:00：與查詢期間有重疊才列出，端點剛好相接不算。 */
    @ParameterizedTest(name = "from={0} to={1} -> {2} 筆")
    @CsvSource(nullValues = "-", value = {
            "-, -, 1",
            "2026-12-01T11:59:59.999999, -, 1",
            "2026-12-01T12:00, -, 0",
            "-, 2026-12-01T10:00:00.000001, 1",
            "-, 2026-12-01T10:00, 0",
            "2026-12-01T08:00, 2026-12-01T10:00, 0",
            "2026-12-01T12:00, 2026-12-01T13:00, 0",
            // 查詢期間在停班內、包住停班、部分重疊
            "2026-12-01T10:30, 2026-12-01T11:00, 1",
            "2026-12-01T00:00, 2026-12-02T00:00, 1",
            "2026-12-01T09:00, 2026-12-01T11:00, 1",
            "2026-12-01T11:00, 2026-12-01T13:00, 1"})
    void list_filtersByOverlap(String from, String to, int expected) throws Exception {
        closure("2026-12-01T10:00", "2026-12-01T12:00");
        List<String> query = new ArrayList<>();
        if (from != null) {
            query.add("from=" + from);
        }
        if (to != null) {
            query.add("to=" + to);
        }

        JsonNode page = list("?" + String.join("&", query));

        assertThat(page.get("totalElements").asInt()).isEqualTo(expected);
        assertThat(starts(page)).hasSize(expected);
    }

    @Test
    void list_includesCancelledOnlyWhenRequested() throws Exception {
        closure("2026-12-01T10:00", "2026-12-01T12:00");
        Long cancelled = closure("2026-12-02T10:00", "2026-12-02T12:00");
        send("POST", PATH + "/" + cancelled + "/cancel", null, admin());

        assertThat(starts(list(""))).containsExactly("2026-12-01T10:00:00");
        assertThat(starts(list("?includeCancelled=false"))).containsExactly("2026-12-01T10:00:00");
        assertThat(starts(list("?includeCancelled=true")))
                .containsExactly("2026-12-02T10:00:00", "2026-12-01T10:00:00");
        // 期間篩選同時套用
        assertThat(starts(list("?includeCancelled=true&from=2026-12-02T00:00")))
                .containsExactly("2026-12-02T10:00:00");
        assertThat(starts(list("?from=2026-12-02T00:00"))).isEmpty();
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', value = {
            "from=abc                                       | from",
            "from=                                          | from",
            "from=2026-12-01                                | from",
            "to=2026-12-01T10:00Z                           | to",
            "to=2026-13-01T10:00                            | to",
            "from=2026-12-01T10:00&to=2026-12-01T10:00      | to",
            "from=2026-12-01T10:00&to=2026-12-01T09:00      | to",
            "page=-1                                        | page",
            "page=abc                                       | page",
            "page=                                          | page",
            "page=99999999999                               | page",
            "page=2147483647                                | page",
            "page=1&page=2                                  | page",
            "size=0                                         | size",
            "size=-5                                        | size",
            "size=101                                       | size",
            "size=1.5                                       | size",
            "sort=reason                                    | sort",
            "sort=unknown,asc                               | sort",
            "sort=createdBy                                 | sort",
            "sort=startsAt,sideways                         | sort",
            "sort=startsAt,asc,id                           | sort",
            "sort=startsAt,                                 | sort",
            "sort=                                          | sort",
            "sort=startsAt&sort=desc                        | sort",
            "includeCancelled=yes                           | includeCancelled",
            "page=x&size=y&sort=z                           | page,size,sort"})
    void list_invalidParameter_gets400(String query, String fields) throws Exception {
        assertFieldErrors(send("GET", PATH + "?" + query, null, admin()), List.of(fields.split(",")));
    }

    // ---- 權限 ----

    static Stream<Arguments> nonAdminRoles() {
        return Stream.of(
                Arguments.of(List.of("EMPLOYEE")),
                Arguments.of(List.of("ENGINEER")),
                Arguments.of(List.of("ADMIN", "ENGINEER")),
                Arguments.of(List.of("ADMIN", "EMPLOYEE")),
                Arguments.of(List.of("EMPLOYEE", "ENGINEER")),
                Arguments.of(List.of("default-roles-smart-ticket")),
                Arguments.of(List.of()));
    }

    /** 沒有權限者一律 403：不檢查請求內容、參數，也不透露紀錄是否存在。 */
    @ParameterizedTest(name = "角色 {0}")
    @MethodSource("nonAdminRoles")
    void nonAdmin_alwaysGets403(List<String> roles) throws Exception {
        Long active = closure("2026-12-01T10:00", "2026-12-01T12:00");
        Long cancelled = closure("2026-12-02T10:00", "2026-12-02T12:00");
        send("POST", PATH + "/" + cancelled + "/cancel", null, admin());
        String token = token("someone", roles);

        List<HttpResponse<String>> responses = List.of(
                send("POST", PATH, VALID_BODY, token),
                send("POST", PATH, "{}", token),
                send("POST", PATH, "not-json", token),
                send("POST", PATH, null, token),
                sendWithType("POST", PATH, "plain", "text/plain", token),
                send("GET", PATH, null, token),
                send("GET", PATH + "?size=0&sort=unknown&from=abc", null, token),
                send("POST", PATH + "/" + active + "/cancel", null, token),
                send("POST", PATH + "/" + cancelled + "/cancel", null, token),
                send("POST", PATH + "/999999/cancel", null, token),
                send("POST", PATH + "/abc/cancel", null, token));

        for (HttpResponse<String> response : responses) {
            assertError(response, 403, "FORBIDDEN");
            assertThat(fieldNames(objectMapper.readTree(response.body())))
                    .containsExactlyInAnyOrder("code", "message");
        }
        assertThat(repository.count()).isEqualTo(2);
        assertThat(repository.findById(active).orElseThrow().getCancelledAt()).isNull();
    }

    /**
     * multipart 請求不得在權限檢查之前被解析（否則缺 boundary 回 500、超過上限回 413）。
     * 解析發生在 Servlet 容器，MockMvc 無法重現，須經真實內嵌 Tomcat。
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("multipartRequests")
    void nonAdminMultipart_gets403(String name, String contentType, String body) throws Exception {
        Long active = closure("2026-12-01T10:00", "2026-12-01T12:00");
        String token = token("someone", List.of("EMPLOYEE"));

        for (String path : List.of(PATH, PATH + "/" + active + "/cancel", PATH + "/999999/cancel")) {
            HttpResponse<String> response = sendWithType("POST", path, body, contentType, token);

            assertError(response, 403, "FORBIDDEN");
            assertThat(fieldNames(objectMapper.readTree(response.body())))
                    .containsExactlyInAnyOrder("code", "message");
        }
        assertThat(repository.count()).isEqualTo(1);
        assertThat(repository.findById(active).orElseThrow().getCancelledAt()).isNull();
    }

    static Stream<Arguments> multipartRequests() {
        // 超過框架預設的單檔 1MB 上限，但低於 Tomcat 預設可丟棄的 2MB，回應不會因連線中斷而遺失
        String large = "--x\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.txt\"\r\n\r\n"
                + "a".repeat(1_100_000) + "\r\n--x--\r\n";
        return Stream.of(
                Arguments.of("沒有 boundary", "multipart/form-data", "abc"),
                Arguments.of("超過大小上限", "multipart/form-data; boundary=x", large));
    }

    /** 用戶端不接受 JSON 時，錯誤回應仍為 9.3 格式的 JSON。 */
    @ParameterizedTest(name = "Accept: {0}")
    @ValueSource(strings = {"application/xml", "text/html"})
    void errorResponses_areJsonWhateverTheClientAccepts(String accept, CapturedOutput output) throws Exception {
        Long cancelled = closure("2026-12-02T10:00", "2026-12-02T12:00");
        send("POST", PATH + "/" + cancelled + "/cancel", null, admin());
        String employee = token("someone", List.of("EMPLOYEE"));

        assertJsonError(sendAccepting(accept, "POST", PATH, VALID_BODY, employee), 403, "FORBIDDEN");
        assertJsonError(sendAccepting(accept, "GET", PATH, null, employee), 403, "FORBIDDEN");
        assertJsonError(sendAccepting(accept, "POST", PATH + "/" + cancelled + "/cancel", null, employee),
                403, "FORBIDDEN");
        assertJsonError(sendAccepting(accept, "POST", PATH + "/999999/cancel", null, admin()),
                404, "WORK_CLOSURE_NOT_FOUND");
        assertJsonError(sendAccepting(accept, "POST", PATH + "/" + cancelled + "/cancel", null, admin()),
                409, "WORK_CLOSURE_ALREADY_CANCELLED");
        // 以下分別經由 @Valid、無法解析內容、參數型別不符的處理方法
        assertJsonError(sendAccepting(accept, "POST", PATH, "{}", admin()), 400, "VALIDATION_FAILED");
        assertJsonError(sendAccepting(accept, "POST", PATH, "not-json", admin()), 400, "VALIDATION_FAILED");
        assertJsonError(sendAccepting(accept, "POST", PATH + "/abc/cancel", null, admin()),
                400, "VALIDATION_FAILED");
        assertThat(output.getAll()).doesNotContain("Failure in @ExceptionHandler");
    }

    @Test
    void realmWithoutRoles_gets403() throws Exception {
        String token = TestTokens.sign(TestTokens.claims().claim("realm_access", null).build());

        assertError(send("GET", PATH, null, token), 403, "FORBIDDEN");
    }

    /** Keycloak 內建的角色不計入業務角色。 */
    @Test
    void adminAmongDefaultRealmRoles_isAllowed() throws Exception {
        String token = token("boss", List.of("default-roles-smart-ticket", "offline_access", "ADMIN"));

        assertThat(send("GET", PATH, null, token).statusCode()).isEqualTo(200);
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
            "POST, /api/work-closures",
            "GET,  /api/work-closures",
            "POST, /api/work-closures/1/cancel"})
    void missingOrInvalidToken_gets401(String method, String path) throws Exception {
        assertError(send(method, path, null, null), 401, "UNAUTHORIZED");
        assertError(send(method, path, null, "invalid.token.value"), 401, "UNAUTHORIZED");
    }

    // ---- 錯誤紀錄 ----

    /** 每個錯誤回應各有一行紀錄，含欄位與規則，不含使用者填的值。 */
    @Test
    void errorResponses_areLoggedWithoutInputValues(CapturedOutput output) throws Exception {
        String secret = "FAKESECRET";
        send("POST", PATH, body(secret, "2026-12-01T18:00", secret.repeat(30)), admin());
        send("POST", PATH, body("2026-12-01T18:00", "2026-12-01T13:00", secret), admin());
        send("GET", PATH + "?sort=" + secret + "&from=" + secret, null, admin());
        send("GET", PATH, null, token("someone", List.of("EMPLOYEE")));
        send("POST", PATH + "/999999/cancel", null, admin());
        Long id = closure("2026-12-01T10:00", "2026-12-01T12:00");
        send("POST", PATH + "/" + id + "/cancel", null, admin());
        send("POST", PATH + "/" + id + "/cancel", null, admin());

        // 多個欄位錯誤的順序不固定，分開比對
        assertLogged(output, "WARN", "startsAt 違反 IsoLocalDateTime");
        assertLogged(output, "WARN", "reason 違反 Size");
        assertLogged(output, "WARN",
                "POST /api/work-closures -> 400 VALIDATION_FAILED：請求內容驗證失敗：endsAt 須晚於 startsAt");
        assertLogged(output, "WARN", "GET /api/work-closures -> 400 VALIDATION_FAILED：查詢參數驗證失敗：from ");
        assertLogged(output, "WARN", "GET /api/work-closures -> 403 FORBIDDEN：只有管理者可以執行此操作");
        assertLogged(output, "WARN",
                "POST /api/work-closures/999999/cancel -> 404 WORK_CLOSURE_NOT_FOUND：找不到臨時停班 999999");
        assertLogged(output, "WARN", "POST /api/work-closures/" + id
                + "/cancel -> 409 WORK_CLOSURE_ALREADY_CANCELLED：臨時停班 " + id + " 已取消，不可再取消");
        assertThat(output.getAll()).doesNotContain(secret);
    }

    // ---- 輔助方法 ----

    /** 錯誤紀錄在回應送出後才寫入，因此等待它出現；恰好一行。 */
    private static void assertLogged(CapturedOutput output, String level, String text)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!output.getAll().contains(text) && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertThat(output.getAll().lines().filter(line -> line.contains(text)).collect(Collectors.toList()))
                .singleElement()
                .satisfies(line -> assertThat(line).contains(" " + level + " "));
    }

    private Long closure(String startsAt, String endsAt) {
        WorkClosure closure = new WorkClosure();
        closure.setStartsAt(LocalDateTime.parse(startsAt));
        closure.setEndsAt(LocalDateTime.parse(endsAt));
        closure.setReason("測試停班");
        closure.setCreatedBy("seed");
        closure.setCreatedAt(LocalDateTime.parse("2026-11-01T09:00"));
        return repository.save(closure).getId();
    }

    private JsonNode list(String query) throws Exception {
        HttpResponse<String> response = send("GET", PATH + query, null, admin());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return objectMapper.readTree(response.body());
    }

    private static List<String> starts(JsonNode page) {
        List<String> starts = new ArrayList<>();
        page.get("content").forEach(item -> starts.add(item.get("startsAt").asText()));
        return starts;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws IOException {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.get("code").asText()).isEqualTo(code);
        assertThat(body.get("message").asText()).isNotBlank();
    }

    private void assertJsonError(HttpResponse<String> response, int status, String code) throws IOException {
        assertError(response, status, code);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                value -> assertThat(value).startsWith(JSON));
    }

    private HttpResponse<String> sendAccepting(String accept, String method, String path, String body,
                                               String token) throws Exception {
        HttpRequest accepting = HttpRequest.newBuilder(request(method, path, body, JSON, token), (n, v) -> true)
                .header("Accept", accept)
                .build();
        return client.send(accepting, HttpResponse.BodyHandlers.ofString());
    }

    private void assertFieldErrors(HttpResponse<String> response, List<String> fields) throws IOException {
        assertError(response, 400, "VALIDATION_FAILED");
        JsonNode errors = objectMapper.readTree(response.body()).get("fieldErrors");
        assertThat(errors).as(response.body()).isNotNull();
        assertThat(fieldNames(errors)).containsExactlyInAnyOrderElementsOf(fields);
    }

    private static String body(String startsAt, String endsAt, String reason) {
        try {
            return new ObjectMapper().writeValueAsString(
                    Map.of("startsAt", startsAt, "endsAt", endsAt, "reason", reason));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String admin() {
        return admin("admin-user");
    }

    private static String admin(String username) {
        return token(username, List.of("ADMIN"));
    }

    private static String token(String username, List<String> roles) {
        return TestTokens.sign(TestTokens.claims()
                .claim("preferred_username", username)
                .claim("realm_access", Map.of("roles", roles))
                .build());
    }

    private HttpResponse<String> send(String method, String path, String body, String token) throws Exception {
        return sendWithType(method, path, body, JSON, token);
    }

    private HttpResponse<String> sendWithType(String method, String path, String body, String contentType,
                                              String token) throws Exception {
        return client.send(request(method, path, body, contentType, token), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest request(String method, String path, String body, String contentType, String token) {
        // 查詢字串中的非 ASCII 字元與 + 需要編碼
        String uri = path.replace("+", URLEncoder.encode("+", StandardCharsets.UTF_8));
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + uri))
                .header("Content-Type", contentType)
                .timeout(Duration.ofSeconds(20))
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder.build();
    }
}

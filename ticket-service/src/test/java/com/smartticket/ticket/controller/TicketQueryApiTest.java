package com.smartticket.ticket.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.ticket.entity.PauseHistory;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.PauseHistoryRepository;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.security.TestTokens;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** 工單查詢 API（architecture.md 4.1、6.5、9.1、9.3），經完整的安全過濾鏈與 H2。 */
@SpringBootTest
@AutoConfigureMockMvc
class TicketQueryApiTest {

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    private static final String PATH = "/api/tickets";
    private static final String OTHER = "bbbbbbbb-0000-4000-8000-000000000002";
    private static final LocalDateTime BASE = LocalDateTime.of(2026, 12, 1, 9, 0);
    private static final List<String> COMMON_FIELDS = List.of(
            "id", "title", "description", "category", "priority", "status", "suggestedTeam", "assignedTeam",
            "assigneeId", "requesterId", "createdAt", "updatedAt", "responseDueAt", "resolutionDueAt",
            "respondedAt", "resolvedAt", "pausedMinutes", "responseBreached", "resolutionBreached");
    private static final List<String> JEV_FIELDS = List.of(
            "needsEscalation", "securityIncident", "difficultyScore", "urgencyScore", "impactScore");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TicketRepository ticketRepository;
    @Autowired
    private StatusTransitionRepository statusTransitionRepository;
    @Autowired
    private PauseHistoryRepository pauseHistoryRepository;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @BeforeEach
    @AfterEach
    void cleanUp() {
        // 記憶體資料庫由多個測試類別共用
        ticketRepository.deleteAll();
    }

    // ---- 回應欄位與可見範圍 ----

    @ParameterizedTest
    @ValueSource(strings = {"ENGINEER", "ADMIN"})
    void staff_seeJevFieldsEvenWhenNull(String role) throws Exception {
        Long id = ticket(OTHER, 0);

        JsonNode detail = ok(PATH + "/" + id, role);
        JsonNode item = ok(PATH, role).get("content").get(0);

        for (JsonNode node : List.of(detail, item)) {
            assertThat(fieldNames(node)).containsExactlyInAnyOrderElementsOf(concat(COMMON_FIELDS, JEV_FIELDS));
            JEV_FIELDS.forEach(field -> assertThat(node.get(field).isNull()).isTrue());
        }
        assertThat(detail.get("requesterId").asText()).isEqualTo(OTHER);
        assertThat(detail.get("createdAt").asText()).isEqualTo("2026-12-01T09:00:00");
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPLOYEE", "offline_access"})
    void nonStaff_seeOnlyOwnTicketsWithoutJevFields(String role) throws Exception {
        Long own = ticket(TestTokens.SUBJECT, 0);
        ticket(OTHER, 1);
        jev(own, true, true, "1.25", "2.50", "3.75");

        JsonNode page = ok(PATH, role);
        assertThat(ids(page)).containsExactly(own);
        assertThat(page.get("totalElements").asLong()).isEqualTo(1);
        assertThat(fieldNames(page.get("content").get(0))).containsExactlyInAnyOrderElementsOf(COMMON_FIELDS);
        assertThat(fieldNames(ok(PATH + "/" + own, role))).containsExactlyInAnyOrderElementsOf(COMMON_FIELDS);
    }

    @Test
    void staff_seeJevValues() throws Exception {
        Long id = ticket(OTHER, 0);
        jev(id, true, false, "1.25", "2.50", "3.75");

        JsonNode detail = ok(PATH + "/" + id, "ADMIN");
        JsonNode item = ok(PATH, "ENGINEER").get("content").get(0);

        for (JsonNode node : List.of(detail, item)) {
            assertThat(node.get("needsEscalation").asBoolean()).isTrue();
            assertThat(node.get("securityIncident").asBoolean()).isFalse();
            assertThat(node.get("difficultyScore").decimalValue()).isEqualByComparingTo("1.25");
            assertThat(node.get("urgencyScore").decimalValue()).isEqualByComparingTo("2.50");
            assertThat(node.get("impactScore").decimalValue()).isEqualByComparingTo("3.75");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPLOYEE", "offline_access"})
    void tokenWithoutSubject_getsEmptyList(String role) throws Exception {
        ticket(TestTokens.SUBJECT, 0);
        ticket(OTHER, 1);
        String token = TestTokens.sign(TestTokens.claims()
                .subject(null)
                .claim("realm_access", Map.of("roles", List.of(role)))
                .build());

        MockHttpServletResponse response = mockMvc
                .perform(get(PATH).header("Authorization", "Bearer " + token))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(ids(body(response))).isEmpty();
        assertThat(body(response).get("totalElements").asLong()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/transitions", "/pauses"})
    void singleTicketChecks(String suffix) throws Exception {
        Long others = ticket(OTHER, 0);

        assertError(send(PATH + "/" + others + suffix, "EMPLOYEE"), 403, "FORBIDDEN", "沒有權限查詢此工單");
        assertError(send(PATH + "/" + others + suffix, "offline_access"), 403, "FORBIDDEN", "沒有權限查詢此工單");
        assertThat(send(PATH + "/999999" + suffix, "EMPLOYEE").getStatus()).isEqualTo(404);
        assertThat(body(send(PATH + "/999999" + suffix, "ADMIN")).get("code").asText())
                .isEqualTo("TICKET_NOT_FOUND");
        assertThat(send(PATH + "/" + others + suffix, "ENGINEER").getStatus()).isEqualTo(200);
        // 多個業務角色：不論工單是否存在都是 403
        for (String path : List.of(PATH + "/" + others + suffix, PATH + "/999999" + suffix)) {
            assertError(send(path, "ENGINEER", "ADMIN"), 403, "FORBIDDEN", "帳號角色設定錯誤，請聯絡系統管理員");
        }
        assertThat(mockMvc.perform(get(PATH + "/" + others + suffix)).andReturn().getResponse().getStatus())
                .isEqualTo(401);
    }

    // ---- 歷程 ----

    @Test
    void transitions_areOldestFirstThenById() throws Exception {
        Ticket ticket = ticketRepository.findById(ticket(TestTokens.SUBJECT, 0)).orElseThrow();
        Long late = transition(ticket, BASE.plusHours(2), "late");
        Long firstAtSameTime = transition(ticket, BASE.plusHours(1), "a");
        Long secondAtSameTime = transition(ticket, BASE.plusHours(1), "b");

        JsonNode list = ok(PATH + "/" + ticket.getId() + "/transitions", "EMPLOYEE");

        assertThat(list.findValues("id")).extracting(JsonNode::asLong)
                .containsExactly(firstAtSameTime, secondAtSameTime, late);
        assertThat(fieldNames(list.get(0))).containsExactlyInAnyOrder(
                "id", "fromStatus", "toStatus", "changedBy", "changedAt", "reason");
        assertThat(list.get(0).get("changedAt").asText()).isEqualTo("2026-12-01T10:00:00");
    }

    @Test
    void pauses_areOldestFirstWithOpenExitAsNull() throws Exception {
        Ticket ticket = ticketRepository.findById(ticket(TestTokens.SUBJECT, 0)).orElseThrow();
        Long open = pause(ticket, BASE.plusHours(3), null);
        Long closed = pause(ticket, BASE.plusHours(1), BASE.plusHours(2));

        JsonNode list = ok(PATH + "/" + ticket.getId() + "/pauses", "EMPLOYEE");

        assertThat(list.findValues("id")).extracting(JsonNode::asLong).containsExactly(closed, open);
        assertThat(fieldNames(list.get(1))).containsExactlyInAnyOrder("id", "enteredAt", "exitedAt", "reason");
        assertThat(list.get(1).get("exitedAt").isNull()).isTrue();
    }

    // ---- 分頁、篩選、排序 ----

    @Test
    void paging_reportsTotalsAndDefaultsToNewestFirst() throws Exception {
        Long oldest = ticket(OTHER, 0);
        Long middle = ticket(OTHER, 1);
        Long newest = ticket(OTHER, 2);

        JsonNode defaults = ok(PATH, "ADMIN");
        assertThat(fieldNames(defaults)).containsExactlyInAnyOrder(
                "content", "page", "size", "totalElements", "totalPages");
        assertThat(defaults.get("size").asInt()).isEqualTo(20);
        assertThat(ids(defaults)).containsExactly(newest, middle, oldest);

        JsonNode second = ok(PATH + "?size=2&page=1", "ADMIN");
        assertThat(ids(second)).containsExactly(oldest);
        assertThat(second.get("totalElements").asLong()).isEqualTo(3);
        assertThat(second.get("totalPages").asInt()).isEqualTo(2);

        // 只寫欄位時遞增
        assertThat(ids(ok(PATH + "?sort=createdAt", "ADMIN"))).containsExactly(oldest, middle, newest);
        assertThat(ok(PATH + "?sort=updatedAt,desc&size=100", "EMPLOYEE").get("totalElements").asLong()).isZero();
        assertThat(ok(PATH + "?unknown=1", "ADMIN").get("totalElements").asLong()).isEqualTo(3);
    }

    @Test
    void sortByPriority_breaksTiesByIdDescending() throws Exception {
        Long p2a = ticket(TestTokens.SUBJECT, 0, Priority.P2);
        Long p1 = ticket(TestTokens.SUBJECT, 1, Priority.P1);
        Long p2b = ticket(TestTokens.SUBJECT, 2, Priority.P2);

        assertThat(ids(ok(PATH + "?sort=priority", "EMPLOYEE"))).containsExactly(p1, p2b, p2a);
        assertThat(ids(ok(PATH + "?sort=priority,desc", "EMPLOYEE"))).containsExactly(p2b, p2a, p1);
    }

    // 三個分數的大小順序各不相同，排序欄位對應寫錯時順序就不符；欄位值為工單代號由小到大
    @ParameterizedTest
    @CsvSource({"difficultyScore, ABC", "urgencyScore, CAB", "impactScore, BCA"})
    void sortByScore_usesRequestedScoreAndPutsNullLast(String field, String ascending) throws Exception {
        Long nullA = ticket(OTHER, 0);
        Long a = ticket(OTHER, 1);
        Long nullB = ticket(OTHER, 2);
        Long b = ticket(OTHER, 3);
        Long c = ticket(OTHER, 4);
        // 依序為 difficulty、urgency、impact
        jev(a, null, null, "1.00", "2.00", "3.00");
        jev(b, null, null, "2.00", "3.00", "1.00");
        jev(c, null, null, "3.00", "1.00", "2.00");
        Map<Character, Long> byName = Map.of('A', a, 'B', b, 'C', c);
        List<Long> scored = ascending.chars().mapToObj(name -> byName.get((char) name)).toList();

        assertThat(ids(ok(PATH + "?sort=" + field + ",asc", "ENGINEER")))
                .containsExactly(scored.get(0), scored.get(1), scored.get(2), nullB, nullA);
        assertThat(ids(ok(PATH + "?sort=" + field + ",desc", "ENGINEER")))
                .containsExactly(scored.get(2), scored.get(1), scored.get(0), nullB, nullA);
        // 分頁時順序一致
        assertThat(ids(ok(PATH + "?sort=" + field + "&size=2&page=1", "ADMIN")))
                .containsExactly(scored.get(2), nullB);
    }

    @Test
    void filters_combineAndFalseExcludesNull() throws Exception {
        Long yes = ticket(OTHER, 0);
        Long no = ticket(OTHER, 1);
        Long unknown = ticket(OTHER, 2);
        jev(yes, true, true, null, null, null);
        jev(no, false, false, null, null, null);
        Ticket target = ticketRepository.findById(unknown).orElseThrow();
        target.setStatus(TicketStatus.ASSIGNED);
        target.setPriority(Priority.P1);
        target.setAssignedTeam("network");
        target.setAssigneeId(7L);
        ticketRepository.save(target);

        for (String name : List.of("needsEscalation", "securityIncident")) {
            assertThat(ids(ok(PATH + "?" + name + "=true", "ADMIN"))).containsExactly(yes);
            assertThat(ids(ok(PATH + "?" + name + "=false", "ENGINEER"))).containsExactly(no);
        }
        for (String query : List.of("status=ASSIGNED", "priority=P1", "assignedTeam=network", "assigneeId=7",
                "status=ASSIGNED&priority=P1&assignedTeam=network&assigneeId=7")) {
            assertThat(ids(ok(PATH + "?" + query, "ADMIN"))).as(query).containsExactly(unknown);
        }
        assertThat(ids(ok(PATH + "?status=ASSIGNED", "EMPLOYEE"))).isEmpty();
    }

    // ---- SQL 敘述數（沒有 N+1）----

    @ParameterizedTest
    @ValueSource(strings = {"EMPLOYEE", "ADMIN"})
    void search_statementCountDoesNotGrowWithResultSize(String role) throws Exception {
        ticketWithHistories(0);
        ticketWithHistories(1);
        ticketWithHistories(2);
        // 第一頁未滿時不需另查總數；超過一頁時多一個計數查詢
        long partialPageOfFew = statementCount(PATH + "?size=20", role, 3);
        long fullPageOfFew = statementCount(PATH + "?size=2", role, 2);

        for (int hours = 3; hours < 12; hours++) {
            ticketWithHistories(hours);
        }

        assertThat(partialPageOfFew).isEqualTo(1);
        assertThat(statementCount(PATH + "?size=20", role, 12)).isEqualTo(partialPageOfFew);
        assertThat(fullPageOfFew).isEqualTo(2);
        assertThat(statementCount(PATH + "?size=10", role, 10)).isEqualTo(fullPageOfFew);
    }

    @ParameterizedTest
    @ValueSource(strings = {"transitions", "pauses"})
    void histories_statementCountDoesNotGrowWithResultSize(String history) throws Exception {
        Ticket ticket = ticketRepository.findById(ticket(TestTokens.SUBJECT, 0)).orElseThrow();
        String uri = PATH + "/" + ticket.getId() + "/" + history;
        transition(ticket, BASE, "a");
        pause(ticket, BASE, BASE.plusMinutes(1));
        // 一次查工單（權限檢查），一次查歷程
        long few = statementCount(uri, "EMPLOYEE", 1);

        for (int hours = 1; hours < 10; hours++) {
            transition(ticket, BASE.plusHours(hours), "b");
            pause(ticket, BASE.plusHours(hours), BASE.plusHours(hours).plusMinutes(1));
        }

        assertThat(few).isEqualTo(2);
        assertThat(statementCount(uri, "EMPLOYEE", 10)).isEqualTo(few);
    }

    // ---- 權限與參數驗證 ----

    @ParameterizedTest
    @ValueSource(strings = {"needsEscalation=true", "securityIncident=false", "needsEscalation=bad",
            "securityIncident=", "sort=difficultyScore", "sort=urgencyScore,desc", "sort=impactScore,bad",
            "sort=createdAt&sort=urgencyScore", "needsEscalation=true&size=0"})
    void employee_restrictedParameterIs403BeforeValidation(String query) throws Exception {
        for (String role : List.of("EMPLOYEE", "offline_access")) {
            assertError(send(PATH + "?" + query, role), 403, "FORBIDDEN", "沒有權限使用此查詢條件");
        }
    }

    @Test
    void multipleRoles_are403BeforeValidation() throws Exception {
        assertError(send(PATH + "?size=0", "EMPLOYEE", "ADMIN"), 403, "FORBIDDEN",
                "帳號角色設定錯誤，請聯絡系統管理員");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "page=-1|page", "page=x|page", "page=2147483647|page", "size=0|size", "size=101|size",
            "size=|size", "page=0&page=1|page", "status=open|status", "status=DONE|status", "priority=P4|priority",
            "assignedTeam=|assignedTeam", "assigneeId=abc|assigneeId", "assigneeId=0|assigneeId",
            "needsEscalation=TRUE|needsEscalation", "securityIncident=1|securityIncident", "sort=title|sort",
            "sort=createdAt,up|sort", "sort=createdAt,asc,desc|sort", "sort=|sort",
            "sort=createdAt&sort=priority|sort"})
    void invalidParameter_is400WithFieldError(String query, String field) throws Exception {
        MockHttpServletResponse response = send(PATH + "?" + query, "ADMIN");

        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode json = body(response);
        assertThat(json.get("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(fieldNames(json.get("fieldErrors"))).containsExactly(field);
    }

    @Test
    void allInvalidParameters_areReportedTogetherWithoutEchoingInput() throws Exception {
        MockHttpServletResponse response = send(PATH + "?page=zzz&size=zzz&status=zzz&sort=zzz", "ADMIN");

        assertThat(fieldNames(body(response).get("fieldErrors")))
                .containsExactlyInAnyOrder("page", "size", "status", "sort");
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).doesNotContain("zzz");
    }

    // ---- 輔助方法 ----

    private Long ticket(String requesterId, int hours) {
        return ticket(requesterId, hours, Priority.P2);
    }

    private Long ticket(String requesterId, int hours, Priority priority) {
        Ticket ticket = new Ticket();
        ticket.setTitle("查詢測試工單");
        ticket.setPriority(priority);
        ticket.setStatus(TicketStatus.OPEN);
        ticket.setRequesterId(requesterId);
        ticket.setCreatedAt(BASE.plusHours(hours));
        return ticketRepository.save(ticket).getId();
    }

    private void jev(Long id, Boolean needsEscalation, Boolean securityIncident,
                     String difficulty, String urgency, String impact) {
        ticketRepository.updateJevResult(id, needsEscalation, securityIncident,
                score(difficulty), score(urgency), score(impact));
    }

    private static BigDecimal score(String text) {
        return text == null ? null : new BigDecimal(text);
    }

    private void ticketWithHistories(int hours) {
        Ticket ticket = ticketRepository.findById(ticket(TestTokens.SUBJECT, hours)).orElseThrow();
        transition(ticket, BASE.plusHours(hours), "a");
        pause(ticket, BASE.plusHours(hours), null);
    }

    /** 送出一次請求期間準備的 SQL 敘述數；同時確認回應筆數，避免空結果讓比較失去意義。 */
    private long statementCount(String uri, String role, int expectedItems) throws Exception {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean wasEnabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            JsonNode json = ok(uri, role);
            long count = statistics.getPrepareStatementCount();
            assertThat(json.isArray() ? json : json.get("content")).hasSize(expectedItems);
            return count;
        } finally {
            statistics.setStatisticsEnabled(wasEnabled);
        }
    }

    private Long transition(Ticket ticket, LocalDateTime at, String reason) {
        StatusTransition transition = new StatusTransition();
        transition.setTicket(ticket);
        transition.setFromStatus(TicketStatus.OPEN);
        transition.setToStatus(TicketStatus.ASSIGNED);
        transition.setChangedBy("SYSTEM");
        transition.setChangedAt(at);
        transition.setReason(reason);
        return statusTransitionRepository.save(transition).getId();
    }

    private Long pause(Ticket ticket, LocalDateTime enteredAt, LocalDateTime exitedAt) {
        PauseHistory pause = new PauseHistory();
        pause.setTicket(ticket);
        pause.setEnteredAt(enteredAt);
        pause.setExitedAt(exitedAt);
        return pauseHistoryRepository.save(pause).getId();
    }

    private MockHttpServletResponse send(String uri, String... roles) throws Exception {
        String token = TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", Arrays.asList(roles)))
                .build());
        return mockMvc.perform(get(URI.create(uri)).header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
    }

    private JsonNode ok(String uri, String role) throws Exception {
        MockHttpServletResponse response = send(uri, role);
        assertThat(response.getStatus()).isEqualTo(200);
        return body(response);
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private void assertError(MockHttpServletResponse response, int status, String code, String message)
            throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        JsonNode json = body(response);
        assertThat(fieldNames(json)).containsExactlyInAnyOrder("code", "message");
        assertThat(json.get("code").asText()).isEqualTo(code);
        assertThat(json.get("message").asText()).isEqualTo(message);
    }

    private static List<Long> ids(JsonNode page) {
        List<Long> ids = new ArrayList<>();
        page.get("content").forEach(item -> ids.add(item.get("id").asLong()));
        return ids;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static List<String> concat(List<String> first, List<String> second) {
        List<String> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }
}

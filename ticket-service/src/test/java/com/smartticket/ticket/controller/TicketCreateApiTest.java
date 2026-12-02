package com.smartticket.ticket.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.JWTClaimsSet;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.security.TestTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** 建單 API（POST /api/tickets）：Token 解讀、權限順序、驗證與回應格式（architecture.md 9.1、9.3）。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TicketCreateApiTest {

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void cleanUp() {
        ticketRepository.deleteAll();
    }

    private static JWTClaimsSet role(String role) {
        return TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of(role)))
                .build();
    }

    @ParameterizedTest(name = "{0} 可建單")
    @ValueSource(strings = {"EMPLOYEE", "ENGINEER", "ADMIN"})
    void anyBusinessRole_gets201AndDto(String roleName) throws Exception {
        HttpResponse<String> response = post(
                "{\"title\":\"印表機故障\",\"description\":\"卡紙\",\"priority\":\"P2\",\"category\":\"NETWORK\"}",
                role(roleName));

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.get("title").asText()).isEqualTo("印表機故障");
        assertThat(body.get("priority").asText()).isEqualTo("P2");
        assertThat(body.get("status").asText()).isEqualTo("ASSIGNED");
        assertThat(body.get("assignedTeam").asText()).isEqualTo("network");
        // DTO 不含 Entity 內部欄位，也不含 Jev 分數
        assertThat(body.has("version")).isFalse();
        assertThat(body.has("requesterId")).isFalse();
        assertThat(body.has("statusTransitions")).isFalse();
        assertThat(body.fieldNames()).toIterable().noneMatch(name -> name.toLowerCase().contains("jev"));

        Ticket saved = ticketRepository.findById(body.get("id").asLong()).orElseThrow();
        assertThat(saved.getRequesterId()).isEqualTo(TestTokens.SUBJECT);
        assertThat(saved.getResponseDueAt()).isNotNull();
        assertThat(saved.getResolutionDueAt()).isNotNull();
        assertThat(saved.getPausedMinutes()).isZero();
    }

    @Test
    void optionalFieldsMissing_isAccepted() throws Exception {
        HttpResponse<String> response = post("{\"title\":\"只有必填\",\"priority\":\"P3\"}", role("EMPLOYEE"));

        assertThat(response.statusCode()).isEqualTo(201);
    }

    /** 不可由請求指定的欄位：沿用專案慣例，未知欄位被忽略，由伺服器決定。 */
    @Test
    void serverControlledFieldsInBody_areIgnored() throws Exception {
        HttpResponse<String> response = post(
                "{\"title\":\"夾帶欄位\",\"priority\":\"P3\",\"requester_id\":\"hacker\",\"requesterId\":\"hacker\","
                        + "\"status\":\"CLOSED\",\"createdAt\":\"2020-01-01T00:00:00\","
                        + "\"created_at\":\"2020-01-01T00:00:00\",\"assigneeId\":99,\"assignedTeam\":\"x\","
                        + "\"responseDueAt\":\"2020-01-01T00:00:00\",\"pausedMinutes\":999}",
                role("EMPLOYEE"));

        assertThat(response.statusCode()).isEqualTo(201);
        Ticket saved = ticketRepository.findById(
                objectMapper.readTree(response.body()).get("id").asLong()).orElseThrow();
        assertThat(saved.getRequesterId()).isEqualTo(TestTokens.SUBJECT);
        assertThat(saved.getStatus()).isNotEqualTo(TicketStatus.CLOSED);
        assertThat(saved.getAssigneeId()).isNotEqualTo(99L);
        assertThat(saved.getAssignedTeam()).isNotEqualTo("x");
        assertThat(saved.getCreatedAt()).isAfter(LocalDateTime.of(2025, 1, 1, 0, 0));
        assertThat(saved.getResponseDueAt()).isAfter(LocalDateTime.of(2025, 1, 1, 0, 0));
        assertThat(saved.getPausedMinutes()).isZero();
    }

    static Stream<String> invalidBodies() {
        return Stream.of(
                "{\"priority\":\"P1\"}",
                "{\"title\":\"\",\"priority\":\"P1\"}",
                "{\"title\":\"   \",\"priority\":\"P1\"}",
                "{\"title\":\"" + "a".repeat(256) + "\",\"priority\":\"P1\"}",
                "{\"title\":\"t\"}",
                "{\"title\":\"t\",\"priority\":\"P4\"}",
                "{\"title\":\"t\",\"priority\":\"p1\"}",
                "{\"title\":\"t\",\"priority\":\"\"}",
                "{\"title\":\"t\",\"priority\":1}",
                "{\"title\":\"t\",\"priority\":\"P1\",\"description\":\"" + "d".repeat(5001) + "\"}",
                "{\"title\":\"t\",\"priority\":\"P1\",\"category\":\"" + "c".repeat(256) + "\"}");
    }

    @ParameterizedTest
    @MethodSource("invalidBodies")
    void invalidBody_gets400ValidationFailedAndNothingSaved(String body) throws Exception {
        HttpResponse<String> response = post(body, role("EMPLOYEE"));

        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode json = objectMapper.readTree(response.body());
        assertThat(json.get("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(ticketRepository.count()).isZero();
    }

    @Test
    void invalidBody_reportsFieldErrorsWithoutEchoingValues() throws Exception {
        HttpResponse<String> response = post("{\"title\":\"\",\"priority\":\"SECRET-VALUE\"}", role("EMPLOYEE"));

        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode json = objectMapper.readTree(response.body());
        assertThat(json.toString()).contains("title").contains("priority").doesNotContain("SECRET-VALUE");
    }

    @Test
    void titleAndDescriptionAtLimit_areAccepted() throws Exception {
        HttpResponse<String> response = post("{\"title\":\"" + "a".repeat(255) + "\",\"priority\":\"P1\","
                + "\"description\":\"" + "d".repeat(5000) + "\"}", role("EMPLOYEE"));

        assertThat(response.statusCode()).isEqualTo(201);
    }

    @Test
    void malformedJson_gets400() throws Exception {
        HttpResponse<String> response = post("{not json", role("EMPLOYEE"));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(objectMapper.readTree(response.body()).get("code").asText()).isEqualTo("VALIDATION_FAILED");
    }

    /** 權限先於內容驗證：多角色即使送出不合法內容也只收到 403。 */
    @ParameterizedTest
    @ValueSource(strings = {"{\"title\":\"t\",\"priority\":\"P1\"}", "{\"priority\":\"bad\"}", "{not json"})
    void multipleBusinessRoles_get403BeforeAnyDataProcessing(String body) throws Exception {
        JWTClaimsSet claims = TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("EMPLOYEE", "ADMIN")))
                .build();

        HttpResponse<String> response = post(body, claims);

        assertThat(response.statusCode()).isEqualTo(403);
        JsonNode json = objectMapper.readTree(response.body());
        assertThat(json.get("code").asText()).isEqualTo("FORBIDDEN");
        assertThat(ticketRepository.count()).isZero();
    }

    @Test
    void noBusinessRole_isNotRejectedForThatReason() throws Exception {
        JWTClaimsSet claims = TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("offline_access")))
                .build();

        assertThat(post("{\"title\":\"t\",\"priority\":\"P3\"}", claims).statusCode()).isEqualTo(201);
    }

    @Test
    void tokenWithoutSubject_gets403() throws Exception {
        JWTClaimsSet claims = TestTokens.claims().subject(null).build();

        HttpResponse<String> response = post("{\"title\":\"t\",\"priority\":\"P3\"}", claims);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(ticketRepository.count()).isZero();
    }

    @Test
    void noToken_gets401() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"title\":\"t\",\"priority\":\"P1\"}"))
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(objectMapper.readTree(response.body()).get("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(ticketRepository.count()).isZero();
    }

    @Test
    void priorityEnumStaysP1ToP3() {
        // 驗證用的 Pattern 與 Priority enum 必須同步
        assertThat(Priority.values()).extracting(Enum::name).containsExactly("P1", "P2", "P3");
    }

    private URI uri() {
        return URI.create("http://localhost:" + port + "/api/tickets");
    }

    private HttpResponse<String> post(String body, JWTClaimsSet claims) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri())
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + TestTokens.sign(claims))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}

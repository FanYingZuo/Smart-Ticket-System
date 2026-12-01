package com.smartticket.ticket.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.JWTClaimsSet;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.security.TestTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** 以真實簽章的 Token 走完整條 API 路徑，驗證 Token 內容的解讀（architecture.md 4.1、9.3）。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TicketTransitionPermissionApiTest {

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
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void cleanUp() {
        ticketRepository.deleteAll();
    }

    /** 負責工程師的資格缺任何一項都回 403，不得回 500。 */
    static Stream<Arguments> tokensNotActingAsAssignee() {
        return Stream.of(
                token("沒有 engineer_id", claims -> claims.claim("engineer_id", null)),
                token("engineer_id 是字串", claims -> claims.claim("engineer_id", "1")),
                token("engineer_id 是小數", claims -> claims.claim("engineer_id", 1.5)),
                token("engineer_id 是 1.0", claims -> claims.claim("engineer_id", 1.0)),
                token("engineer_id 是 0", claims -> claims.claim("engineer_id", 0)),
                token("engineer_id 是負數", claims -> claims.claim("engineer_id", -1)),
                // 2^64 + 1：直接取低 64 位元會變成 1
                token("engineer_id 超出 long", claims -> claims.claim("engineer_id",
                        BigInteger.ONE.shiftLeft(64).add(BigInteger.ONE))),
                token("engineer_id 是布林", claims -> claims.claim("engineer_id", true)),
                token("engineer_id 是陣列", claims -> claims.claim("engineer_id", List.of(1))),
                token("engineer_id 是物件", claims -> claims.claim("engineer_id", Map.of("id", 1))),
                token("沒有 realm_access", claims -> claims.claim("realm_access", null)),
                token("realm_access 是字串", claims -> claims.claim("realm_access", "ENGINEER")),
                token("realm_access 是陣列", claims -> claims.claim("realm_access", List.of("ENGINEER"))),
                token("realm_access 沒有 roles", claims -> claims.claim("realm_access", Map.of())),
                token("roles 是字串", claims -> claims.claim("realm_access", Map.of("roles", "ENGINEER"))),
                token("roles 是物件", claims -> claims.claim("realm_access",
                        Map.of("roles", Map.of("ENGINEER", true)))),
                token("roles 內不是字串", claims -> claims.claim("realm_access",
                        Map.of("roles", List.of(1, true)))),
                // 角色只看 realm_access，其他位置的同名內容不算
                token("角色放在頂層 roles", claims -> claims.claim("realm_access", null)
                        .claim("roles", List.of("ENGINEER"))),
                token("EMPLOYEE 帶 engineer_id", claims -> claims.claim("realm_access", roles("EMPLOYEE"))),
                token("ADMIN 帶 engineer_id", claims -> claims.claim("realm_access", roles("ADMIN"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tokensNotActingAsAssignee")
    void tokenNotActingAsAssignee_gets403(String description, UnaryOperator<JWTClaimsSet.Builder> change)
            throws Exception {
        Long id = ticket(TicketStatus.ASSIGNED, "someone-else");

        HttpResponse<String> response = put(id, "PENDING", change.apply(TestTokens.claims()).build());

        assertForbidden(response, "沒有權限操作此工單");
        assertUnchanged(id, TicketStatus.ASSIGNED);
    }

    /** Keycloak 的 realm_access 另含預設角色，不影響業務角色的判斷。 */
    @Test
    void engineerAmongDefaultRealmRoles_isAllowed() throws Exception {
        Long id = ticket(TicketStatus.ASSIGNED, "someone-else");

        HttpResponse<String> response = put(id, "PENDING", TestTokens.claims()
                .claim("realm_access", Map.of("roles",
                        List.of("default-roles-smart-ticket", "offline_access", "ENGINEER")))
                .build());

        assertThat(response.statusCode()).isEqualTo(200);
    }

    /** 預設 Token 兼為開單人與負責工程師、轉移合法，多一個業務角色仍回 403。 */
    @Test
    void multipleBusinessRoles_get403() throws Exception {
        Long id = ticket(TicketStatus.ASSIGNED, TestTokens.SUBJECT);
        JWTClaimsSet claims = TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("offline_access", "ENGINEER", "ADMIN")))
                .build();

        assertForbidden(put(id, "PENDING", claims), "帳號角色設定錯誤，請聯絡系統管理員");
        assertUnchanged(id, TicketStatus.ASSIGNED);
        // 工單不存在時同樣回 403，不回 404
        assertForbidden(put(999_999L, "PENDING", claims), "帳號角色設定錯誤，請聯絡系統管理員");
    }

    @Test
    void repeatedSameRole_isNotMultipleRoles() throws Exception {
        Long id = ticket(TicketStatus.ASSIGNED, "someone-else");

        HttpResponse<String> response = put(id, "PENDING", TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of("ENGINEER", "ENGINEER")))
                .build());

        assertThat(response.statusCode()).isEqualTo(200);
    }

    @Test
    void tokenWithoutSubject_isNotTheRequester() throws Exception {
        Long id = ticket(TicketStatus.RESOLVED, "");

        HttpResponse<String> response = put(id, "CLOSED", TestTokens.claims()
                .subject(null)
                .claim("realm_access", roles("EMPLOYEE"))
                .build());

        assertForbidden(response, "沒有權限操作此工單");
        assertUnchanged(id, TicketStatus.RESOLVED);
    }

    @Test
    void employeeRequester_canCloseOwnTicket() throws Exception {
        Long id = ticket(TicketStatus.RESOLVED, TestTokens.SUBJECT);

        HttpResponse<String> response = put(id, "CLOSED", TestTokens.claims()
                .claim("preferred_username", "employee-a")
                .claim("realm_access", roles("EMPLOYEE"))
                .claim("engineer_id", null)
                .build());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(id))
                .singleElement()
                .satisfies(history -> assertThat(history.getChangedBy()).isEqualTo("employee-a"));
    }

    @Test
    void assigneeWhoIsNotRequester_cannotClose() throws Exception {
        Long id = ticket(TicketStatus.RESOLVED, "someone-else");

        HttpResponse<String> response = put(id, "CLOSED", TestTokens.claims().build());

        assertForbidden(response, "只有開單人可以結案");
        assertUnchanged(id, TicketStatus.RESOLVED);
    }

    @Test
    void openToAssigned_isForbiddenViaApi() throws Exception {
        Long id = ticket(TicketStatus.OPEN, TestTokens.SUBJECT);

        HttpResponse<String> response = put(id, "ASSIGNED", TestTokens.claims().build());

        assertForbidden(response, "OPEN -> ASSIGNED 是系統動作，不能經 API 執行");
        assertUnchanged(id, TicketStatus.OPEN);
    }

    private static Arguments token(String description, UnaryOperator<JWTClaimsSet.Builder> change) {
        return Arguments.of(description, change);
    }

    private static Map<String, Object> roles(String role) {
        return Map.of("roles", List.of(role));
    }

    private void assertForbidden(HttpResponse<String> response, String message) throws Exception {
        assertThat(response.statusCode()).isEqualTo(403);
        JsonNode body = objectMapper.readTree(response.body());
        List<String> fields = new ArrayList<>();
        body.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("code", "message");
        assertThat(body.get("code").asText()).isEqualTo("FORBIDDEN");
        assertThat(body.get("message").asText()).isEqualTo(message);
    }

    private void assertUnchanged(Long id, TicketStatus status) {
        assertThat(ticketRepository.findById(id).orElseThrow().getStatus()).isEqualTo(status);
        assertThat(statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(id)).isEmpty();
    }

    private Long ticket(TicketStatus status, String requesterId) {
        Ticket ticket = new Ticket();
        ticket.setTitle("權限 API 測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setStatus(status);
        ticket.setRequesterId(requesterId);
        ticket.setAssigneeId(TestTokens.ENGINEER_ID);
        return ticketRepository.save(ticket).getId();
    }

    private HttpResponse<String> put(Long id, String toStatus, JWTClaimsSet claims) throws Exception {
        HttpRequest request = HttpRequest
                .newBuilder(URI.create("http://localhost:" + port + "/api/tickets/" + id + "/transition"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + TestTokens.sign(claims))
                .PUT(HttpRequest.BodyPublishers.ofString("{\"toStatus\":\"" + toStatus + "\"}"))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}

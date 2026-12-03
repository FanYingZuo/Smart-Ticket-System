package com.smartticket.ticket.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.security.TestTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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

import static org.assertj.core.api.Assertions.assertThat;

/** 轉派 API（architecture.md 3.4、4.1）。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ticket.assignment.teams.general=1,2",
        "ticket.assignment.teams.network=3,4",
        "ticket.assignment.teams.empty="
})
class TicketAssignApiTest {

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

    @ParameterizedTest
    @EnumSource(value = TicketStatus.class, names = {"ASSIGNED", "PENDING"})
    void assigneeMovesTicketToLeastLoadedEngineerAndKeepsStatusAndSla(TicketStatus status) throws Exception {
        ticket(TicketStatus.ASSIGNED, "network", 3L);
        Ticket ticket = ticket(status, "general", TestTokens.ENGINEER_ID);
        Ticket before = reload(ticket);

        HttpResponse<String> response = assign(ticket.getId(), "network", "網路設備問題", TestTokens.bearer());

        assertThat(response.statusCode()).isEqualTo(200);
        Ticket after = reload(ticket);
        assertThat(after.getAssignedTeam()).isEqualTo("network");
        assertThat(after.getAssigneeId()).isEqualTo(4L);
        assertThat(after.getStatus()).isEqualTo(status);
        assertThat(after.getResponseDueAt()).isEqualTo(before.getResponseDueAt());
        assertThat(after.getResolutionDueAt()).isEqualTo(before.getResolutionDueAt());
        assertThat(after.getRespondedAt()).isEqualTo(before.getRespondedAt());
        assertThat(after.getPausedMinutes()).isEqualTo(before.getPausedMinutes());
        List<StatusTransition> history = history(ticket);
        assertThat(history).singleElement().satisfies(entry -> {
            assertThat(entry.getFromStatus()).isEqualTo(status);
            assertThat(entry.getToStatus()).isEqualTo(status);
            assertThat(entry.getChangedBy()).isEqualTo(TestTokens.USERNAME);
            assertThat(entry.getReason()).isEqualTo("轉派：general -> network；網路設備問題");
        });
    }

    @Test
    void adminMayReassignAnyTicket() throws Exception {
        Ticket ticket = ticket(TicketStatus.ASSIGNED, "general", 2L);

        assertThat(assign(ticket.getId(), "network", null, bearer("ADMIN")).statusCode()).isEqualTo(200);
        assertThat(reload(ticket).getAssigneeId()).isEqualTo(3L);
    }

    @Test
    void longReasonIsTruncatedToColumnLength() throws Exception {
        Ticket ticket = ticket(TicketStatus.ASSIGNED, "general", TestTokens.ENGINEER_ID);

        assertThat(assign(ticket.getId(), "network", "長".repeat(255), TestTokens.bearer()).statusCode())
                .isEqualTo(200);
        assertThat(history(ticket)).singleElement()
                .satisfies(entry -> assertThat(entry.getReason()).hasSize(255));
    }

    @Test
    void otherCallersAreForbiddenAndNothingChanges() throws Exception {
        Ticket ticket = ticket(TicketStatus.ASSIGNED, "general", 2L);

        // 另一位工程師、開單人身分的員工、同時帶兩個業務角色
        assertError(assign(ticket.getId(), "network", null, TestTokens.bearer()), 403, "FORBIDDEN");
        assertError(assign(ticket.getId(), "network", null, bearer("EMPLOYEE")), 403, "FORBIDDEN");
        assertError(assign(ticket.getId(), "network", null, bearer("ADMIN", "ENGINEER")), 403, "FORBIDDEN");

        assertThat(reload(ticket).getAssigneeId()).isEqualTo(2L);
        assertThat(history(ticket)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = TicketStatus.class, names = {"OPEN", "RESOLVED", "CLOSED"})
    void onlyUnfinishedTicketsMayBeReassigned(TicketStatus status) throws Exception {
        Ticket ticket = ticket(status, "general", TestTokens.ENGINEER_ID);

        assertError(assign(ticket.getId(), "network", null, bearer("ADMIN")), 409, "REASSIGNMENT_NOT_ALLOWED");
    }

    @Test
    void rejectsBadTargets() throws Exception {
        Ticket ticket = ticket(TicketStatus.ASSIGNED, "general", TestTokens.ENGINEER_ID);
        String token = TestTokens.bearer();

        assertError(assign(ticket.getId(), "general", null, token), 409, "REASSIGNMENT_NOT_ALLOWED");
        assertError(assign(ticket.getId(), "empty", null, token), 409, "NO_ASSIGNEE_AVAILABLE");
        assertError(assign(ticket.getId(), "nope", null, token), 400, "VALIDATION_FAILED");
        assertError(assign(ticket.getId(), " ", null, token), 400, "VALIDATION_FAILED");
        assertError(assign(ticket.getId() + 999, "network", null, token), 404, "TICKET_NOT_FOUND");
        assertThat(history(ticket)).isEmpty();
    }

    private Ticket ticket(TicketStatus status, String team, Long assigneeId) {
        Ticket ticket = new Ticket();
        ticket.setTitle("測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setStatus(status);
        ticket.setRequesterId(TestTokens.SUBJECT);
        ticket.setAssignedTeam(team);
        ticket.setAssigneeId(assigneeId);
        ticket.setCreatedAt(LocalDateTime.of(2026, 12, 1, 9, 0));
        ticket.setResponseDueAt(LocalDateTime.of(2026, 12, 1, 10, 0));
        ticket.setResolutionDueAt(LocalDateTime.of(2026, 12, 2, 9, 0));
        return ticketRepository.save(ticket);
    }

    private Ticket reload(Ticket ticket) {
        return ticketRepository.findById(ticket.getId()).orElseThrow();
    }

    private List<StatusTransition> history(Ticket ticket) {
        return statusTransitionRepository.findAll().stream()
                .filter(entry -> entry.getTicket().getId().equals(ticket.getId()))
                .toList();
    }

    private static String bearer(String... roles) {
        return "Bearer " + TestTokens.sign(TestTokens.claims()
                .claim("realm_access", Map.of("roles", List.of(roles)))
                .build());
    }

    private HttpResponse<String> assign(Long id, String team, String reason, String authorization) throws Exception {
        Map<String, String> body = reason == null ? Map.of("team", team) : Map.of("team", team, "reason", reason);
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/tickets/" + id + "/assign"))
                .header("Authorization", authorization)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.get("code").asText()).isEqualTo(code);
    }
}

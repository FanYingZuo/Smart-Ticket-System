package com.smartticket.ticket.service;

import com.smartticket.ticket.assignment.AssignmentProperties;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 規則式自動分派的組別決定與挑人規則（architecture.md 3.4）。
 * 每個案例以自訂的 {@link AssignmentProperties} 建立 Service，資料用 H2 實際寫入與計數。
 * 刻意不加 @Transactional：以 TransactionTemplate 模擬建單的交易。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TicketTransitionServiceTest.ClockTestConfig.class)
@ExtendWith(OutputCaptureExtension.class)
class AutoAssignmentServiceTest {

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private TicketTransitionService transitionService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
    }

    private static AssignmentProperties config(String defaultTeam) {
        return new AssignmentProperties(defaultTeam,
                Map.of("general", List.of(2L, 1L), "network", List.of(30L, 10L, 20L), "empty", List.of()),
                Map.of("NETWORK", "network", "GHOST", "no-such-team", "VOID", "empty"));
    }

    private AutoAssignmentService service(AssignmentProperties properties) {
        return new AutoAssignmentService(properties, ticketRepository, transitionService);
    }

    private Ticket assignNew(AssignmentProperties properties, String category) {
        Long id = new TransactionTemplate(transactionManager).execute(status -> {
            Ticket ticket = newTicket(category, TicketStatus.OPEN, null);
            service(properties).assign(ticket);
            return ticket.getId();
        });
        return ticketRepository.findById(id).orElseThrow();
    }

    private Ticket newTicket(String category, TicketStatus status, Long assigneeId) {
        Ticket ticket = new Ticket();
        ticket.setTitle("自動分派測試");
        ticket.setCategory(category);
        ticket.setPriority(Priority.P3);
        ticket.setRequesterId("requester-under-test");
        ticket.setStatus(status);
        ticket.setAssigneeId(assigneeId);
        return ticketRepository.save(ticket);
    }

    private List<StatusTransition> history(Ticket ticket) {
        return statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(ticket.getId());
    }

    @Test
    void mappedCategory_usesMappedTeam() {
        Ticket ticket = assignNew(config("general"), "NETWORK");

        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(ticket.getAssignedTeam()).isEqualTo("network");
        assertThat(ticket.getAssigneeId()).isEqualTo(10L);
        assertThat(history(ticket)).singleElement().satisfies(h -> {
            assertThat(h.getChangedBy()).isEqualTo("SYSTEM");
            assertThat(h.getFromStatus()).isEqualTo(TicketStatus.OPEN);
            assertThat(h.getToStatus()).isEqualTo(TicketStatus.ASSIGNED);
            assertThat(h.getReason()).doesNotContain("預設組別");
        });
    }

    @Test
    void nullCategory_usesDefaultTeamAndSaysSoInReason() {
        Ticket ticket = assignNew(config("general"), null);

        assertThat(ticket.getAssignedTeam()).isEqualTo("general");
        assertThat(ticket.getAssigneeId()).isEqualTo(1L);
        assertThat(history(ticket)).singleElement()
                .satisfies(h -> assertThat(h.getReason()).contains("預設組別"));
    }

    @Test
    void unknownCategory_usesDefaultTeamAndSaysSoInReason() {
        Ticket ticket = assignNew(config("general"), "UNKNOWN");

        assertThat(ticket.getAssignedTeam()).isEqualTo("general");
        assertThat(history(ticket)).singleElement()
                .satisfies(h -> assertThat(h.getReason()).contains("預設組別"));
    }

    @Test
    void picksEngineerWithFewestUnfinishedTickets() {
        // 10 有 2 張、20 有 1 張、30 有 3 張
        newTicket("x", TicketStatus.ASSIGNED, 10L);
        newTicket("x", TicketStatus.PENDING, 10L);
        newTicket("x", TicketStatus.ASSIGNED, 20L);
        for (int i = 0; i < 3; i++) {
            newTicket("x", TicketStatus.ASSIGNED, 30L);
        }

        assertThat(assignNew(config("general"), "NETWORK").getAssigneeId()).isEqualTo(20L);
    }

    @Test
    void tie_picksSmallestEngineerId() {
        // 三人各 1 張，名單順序為 30、10、20，仍應挑 10
        newTicket("x", TicketStatus.ASSIGNED, 30L);
        newTicket("x", TicketStatus.ASSIGNED, 10L);
        newTicket("x", TicketStatus.PENDING, 20L);

        assertThat(assignNew(config("general"), "NETWORK").getAssigneeId()).isEqualTo(10L);
    }

    @Test
    void resolvedAndClosed_doNotCount() {
        // 10 只有已解決與已結案的工單；若被計入，10 會有 3 張而輸給只有 1 張的 20
        newTicket("x", TicketStatus.RESOLVED, 10L);
        newTicket("x", TicketStatus.RESOLVED, 10L);
        newTicket("x", TicketStatus.CLOSED, 10L);
        newTicket("x", TicketStatus.ASSIGNED, 20L);
        newTicket("x", TicketStatus.ASSIGNED, 30L);

        assertThat(assignNew(config("general"), "NETWORK").getAssigneeId()).isEqualTo(10L);
    }

    @Test
    void newAssignment_countsAsUnfinishedForNextOne() {
        AssignmentProperties properties = config("general");

        assertThat(assignNew(properties, "NETWORK").getAssigneeId()).isEqualTo(10L);
        assertThat(assignNew(properties, "NETWORK").getAssigneeId()).isEqualTo(20L);
        assertThat(assignNew(properties, "NETWORK").getAssigneeId()).isEqualTo(30L);
        assertThat(assignNew(properties, "NETWORK").getAssigneeId()).isEqualTo(10L);
    }

    @Test
    void teamWithoutEngineers_staysOpenAndLogsWarn(CapturedOutput output) {
        Ticket ticket = assignNew(config("general"), "VOID");

        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.OPEN);
        assertThat(ticket.getAssigneeId()).isNull();
        assertThat(ticket.getAssignedTeam()).isNull();
        assertThat(ticket.getRespondedAt()).isNull();
        assertThat(history(ticket)).isEmpty();
        assertThat(output.getAll()).contains("WARN").contains("組別內沒有工程師");
    }

    @Test
    void mappedTeamNotInTeamList_staysOpen() {
        Ticket ticket = assignNew(config("general"), "GHOST");

        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.OPEN);
        assertThat(history(ticket)).isEmpty();
    }

    @Test
    void defaultTeamNotConfigured_unmappedCategoryStaysOpenAndLogsWarn(CapturedOutput output) {
        Ticket ticket = assignNew(config(null), "UNKNOWN");

        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.OPEN);
        assertThat(ticket.getAssigneeId()).isNull();
        assertThat(output.getAll()).contains("WARN").contains("未設定預設組別");
    }

    @Test
    void defaultTeamNotConfigured_mappedCategoryStillAssigned() {
        Ticket ticket = assignNew(config(" "), "NETWORK");

        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(ticket.getAssignedTeam()).isEqualTo("network");
    }

    @Test
    void emptyConfiguration_staysOpenWithoutError() {
        Ticket ticket = assignNew(new AssignmentProperties(null, null, null), "NETWORK");

        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.OPEN);
    }
}

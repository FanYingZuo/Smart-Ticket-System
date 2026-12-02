package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 建單流程接上自動分派的整合測試：同一個交易內儲存工單並呼叫 {@link AutoAssignmentService}，
 * 名單由設定綁定（此處以屬性覆寫）。目前專案尚無建單 API／Service，這裡以相同的呼叫順序模擬。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "ticket.assignment.default-team=general",
        "ticket.assignment.teams.general=7,8",
        "ticket.assignment.teams.network=3",
        "ticket.assignment.category-teams.NETWORK=network"})
@Import(TicketTransitionServiceTest.ClockTestConfig.class)
class AutoAssignmentOnCreateTest {

    @Autowired
    private AutoAssignmentService autoAssignmentService;

    @Autowired
    private TicketTransitionService transitionService;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
    }

    private Long createTicket(String category, boolean autoAssign) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            Ticket ticket = new Ticket();
            ticket.setTitle("建單整合測試");
            ticket.setCategory(category);
            ticket.setPriority(Priority.P3);
            ticket.setRequesterId("requester-under-test");
            ticket = ticketRepository.save(ticket);
            if (autoAssign) {
                autoAssignmentService.assign(ticket);
            }
            return ticket.getId();
        });
    }

    @Test
    void createdTicket_isAssignedWithAssigneeTeamHistoryAndRespondedAt() {
        Long id = createTicket("NETWORK", true);

        Ticket ticket = ticketRepository.findById(id).orElseThrow();
        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(ticket.getAssigneeId()).isEqualTo(3L);
        assertThat(ticket.getAssignedTeam()).isEqualTo("network");
        assertThat(ticket.getRespondedAt()).isNotNull();
        assertThat(ticket.getResponseBreached()).isNotNull();
        List<StatusTransition> history = statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(id);
        assertThat(history).singleElement().satisfies(h -> {
            assertThat(h.getChangedBy()).isEqualTo("SYSTEM");
            assertThat(h.getFromStatus()).isEqualTo(TicketStatus.OPEN);
            assertThat(h.getToStatus()).isEqualTo(TicketStatus.ASSIGNED);
        });
    }

    @Test
    void createdTicketWithoutCategory_usesDefaultTeam() {
        Long id = createTicket(null, true);

        Ticket ticket = ticketRepository.findById(id).orElseThrow();
        assertThat(ticket.getAssignedTeam()).isEqualTo("general");
        assertThat(ticket.getAssigneeId()).isEqualTo(7L);
    }

    @Test
    void openToAssigned_stillRejectedForUsers() {
        Long id = createTicket("NETWORK", false);
        TicketCaller admin = new TicketCaller("sub-admin", "admin_a", Set.of("ADMIN"), null);

        assertThatThrownBy(() -> transitionService.transitionByUser(id, TicketStatus.ASSIGNED, null, admin))
                .isInstanceOf(BusinessException.class);
        assertThat(ticketRepository.findById(id).orElseThrow().getStatus()).isEqualTo(TicketStatus.OPEN);
    }
}

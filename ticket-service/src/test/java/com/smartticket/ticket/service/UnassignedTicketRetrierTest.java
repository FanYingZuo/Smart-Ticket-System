package com.smartticket.ticket.service;

import com.smartticket.ticket.assignment.AssignmentProperties;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 啟動補分派（暫定需求）：每張獨立交易，單張失敗不影響其他張。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TicketTransitionServiceTest.ClockTestConfig.class)
class UnassignedTicketRetrierTest {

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

    private static AssignmentProperties staffed() {
        return new AssignmentProperties("general", Map.of("general", List.of(1L)), Map.of());
    }

    private static AssignmentProperties unstaffed() {
        return new AssignmentProperties("general", Map.of("general", List.of()), Map.of());
    }

    private UnassignedTicketRetrier retrier(AutoAssignmentService service) {
        return new UnassignedTicketRetrier(ticketRepository, service, transactionManager);
    }

    private AutoAssignmentService service(AssignmentProperties properties) {
        return new AutoAssignmentService(properties, ticketRepository, transitionService);
    }

    private Long open() {
        return open(null);
    }

    private Long open(java.time.LocalDateTime createdAt) {
        Ticket ticket = new Ticket();
        ticket.setTitle("補分派測試");
        ticket.setPriority(Priority.P3);
        ticket.setRequesterId("requester-under-test");
        ticket.setCreatedAt(createdAt);
        ticket.setStatus(TicketStatus.OPEN);
        return ticketRepository.save(ticket).getId();
    }

    @Test
    void staffedTeam_assignsOpenUnassignedTickets() {
        Long a = open();
        Long b = open();

        assertThat(retrier(service(staffed())).retryUnassigned()).isEqualTo(2);

        for (Long id : List.of(a, b)) {
            Ticket t = ticketRepository.findById(id).orElseThrow();
            assertThat(t.getStatus()).isEqualTo(TicketStatus.ASSIGNED);
            assertThat(t.getAssigneeId()).isEqualTo(1L);
            assertThat(t.getRespondedAt()).isNotNull();
            assertThat(statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(id))
                    .extracting(StatusTransition::getChangedBy).containsExactly("SYSTEM");
        }
    }

    @Test
    void oldestTicketsAreProcessedFirst() {
        // 先寫入較新的單（id 較小），再寫入較舊的單；舊單應先處理而拿到 engineer 1
        Long newer = open(java.time.LocalDateTime.of(2026, 11, 30, 10, 0));
        Long older = open(java.time.LocalDateTime.of(2026, 11, 29, 10, 0));
        AssignmentProperties two = new AssignmentProperties("general", Map.of("general", List.of(1L, 2L)), Map.of());

        assertThat(retrier(service(two)).retryUnassigned()).isEqualTo(2);

        assertThat(ticketRepository.findById(older).orElseThrow().getAssigneeId()).isEqualTo(1L);
        assertThat(ticketRepository.findById(newer).orElseThrow().getAssigneeId()).isEqualTo(2L);
    }

    @Test
    void stillNoEngineer_staysOpen() {
        Long id = open();

        assertThat(retrier(service(unstaffed())).retryUnassigned()).isZero();

        assertThat(ticketRepository.findById(id).orElseThrow().getStatus()).isEqualTo(TicketStatus.OPEN);
        assertThat(statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(id)).isEmpty();
    }

    @Test
    void alreadyAssignedTickets_areNotTouched() {
        Long id = open();
        retrier(service(staffed())).retryUnassigned();

        assertThat(retrier(service(staffed())).retryUnassigned()).isZero();
        assertThat(statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(id)).hasSize(1);
    }

    @Test
    void singleFailure_doesNotAffectOthers() {
        Long bad = open();
        Long good = open();
        AutoAssignmentService failingOnFirst = new AutoAssignmentService(staffed(), ticketRepository,
                transitionService) {
            @Override
            public boolean assign(Ticket ticket) {
                if (ticket.getId().equals(bad)) {
                    throw new IllegalStateException("boom");
                }
                return super.assign(ticket);
            }
        };

        assertThat(retrier(failingOnFirst).retryUnassigned()).isEqualTo(1);

        assertThat(ticketRepository.findById(bad).orElseThrow().getStatus()).isEqualTo(TicketStatus.OPEN);
        assertThat(ticketRepository.findById(good).orElseThrow().getStatus()).isEqualTo(TicketStatus.ASSIGNED);
    }

    @Test
    void onApplicationReady_neverThrows() {
        AutoAssignmentService alwaysFailing = new AutoAssignmentService(staffed(), ticketRepository,
                transitionService) {
            @Override
            public boolean assign(Ticket ticket) {
                throw new IllegalStateException("boom");
            }
        };
        open();

        retrier(alwaysFailing).onApplicationReady();
    }
}

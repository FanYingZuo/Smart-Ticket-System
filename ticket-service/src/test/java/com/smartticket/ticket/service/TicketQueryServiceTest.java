package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.repository.PauseHistoryRepository;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TicketQueryServiceTest {

    @Mock
    private TicketRepository ticketRepository;
    @Mock
    private StatusTransitionRepository statusTransitionRepository;
    @Mock
    private PauseHistoryRepository pauseHistoryRepository;
    @InjectMocks
    private TicketQueryService service;

    @Test
    void multipleBusinessRoles_areRejectedBeforeAnyQuery() {
        TicketCaller caller = caller("owner", "ENGINEER", "ADMIN");

        assertForbidden(() -> service.get(1L, caller));
        assertForbidden(() -> service.transitions(1L, caller));
        assertForbidden(() -> service.pauses(1L, caller));
        assertForbidden(() -> service.search(criteria(null, TicketSortField.CREATED_AT), caller));
        assertForbidden(() -> service.requireSearchPermission(Set.of(), List.of(), caller));
        assertForbidden(() -> service.canViewJevResult(caller));
        verifyNoInteractions(ticketRepository, statusTransitionRepository, pauseHistoryRepository);
    }

    @ParameterizedTest
    @CsvSource({"EMPLOYEE, false", "SERVICE, false", "ENGINEER, true", "ADMIN, true"})
    void jevResultVisibility_dependsOnRole(String role, boolean visible) {
        assertThat(service.canViewJevResult(caller("u", role))).isEqualTo(visible);
    }

    @ParameterizedTest
    @ValueSource(strings = {"needsEscalation", "securityIncident"})
    void restrictedFilter_isForbiddenForEmployeeAndNoRole(String name) {
        assertForbidden(() -> service.requireSearchPermission(Set.of(name), List.of(), caller("u", "EMPLOYEE")));
        assertForbidden(() -> service.requireSearchPermission(Set.of(name), List.of(), caller("u")));
        assertThatCode(() -> service.requireSearchPermission(Set.of(name), List.of(), caller("u", "ENGINEER")))
                .doesNotThrowAnyException();
        assertThatCode(() -> service.requireSearchPermission(Set.of(name), List.of(), caller("u", "ADMIN")))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @EnumSource(TicketSortField.class)
    void sortPermission_dependsOnField(TicketSortField field) {
        TicketCaller employee = caller("u", "EMPLOYEE");
        if (field.isJevScore()) {
            assertForbidden(() -> service.requireSearchPermission(
                    Set.of("sort"), List.of("createdAt", field.property()), employee));
            // 條件已組好時也再檢查一次
            assertForbidden(() -> service.search(criteria(null, field), employee));
            verifyNoInteractions(ticketRepository);
        } else {
            assertThatCode(() -> service.requireSearchPermission(
                    Set.of("sort"), List.of(field.property()), employee)).doesNotThrowAnyException();
        }
    }

    @Test
    void restrictedCriteria_isForbiddenForEmployee() {
        assertForbidden(() -> service.search(
                criteria(false, TicketSortField.CREATED_AT), caller("u", "EMPLOYEE")));
        verifyNoInteractions(ticketRepository);
    }

    @Test
    void missingTicket_is404EvenForEmployee() {
        when(ticketRepository.findById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(9L, caller("u", "EMPLOYEE")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TICKET_NOT_FOUND));
    }

    @Test
    void othersTicket_isForbiddenForNonStaff_andHistoryIsNotQueried() {
        when(ticketRepository.findById(1L)).thenReturn(Optional.of(ticket("owner")));

        for (TicketCaller caller : List.of(caller("other", "EMPLOYEE"), caller("other"), caller(null, "EMPLOYEE"))) {
            assertForbidden(() -> service.get(1L, caller));
            assertForbidden(() -> service.transitions(1L, caller));
            assertForbidden(() -> service.pauses(1L, caller));
        }
        verifyNoInteractions(statusTransitionRepository, pauseHistoryRepository);
    }

    @ParameterizedTest
    @CsvSource({"owner, EMPLOYEE", "owner, SERVICE", "other, ENGINEER", "other, ADMIN"})
    void ownerOrStaff_canRead(String userId, String role) {
        Ticket ticket = ticket("owner");
        when(ticketRepository.findById(1L)).thenReturn(Optional.of(ticket));
        TicketCaller caller = caller(userId, role);

        assertThat(service.get(1L, caller)).isSameAs(ticket);
        assertThat(service.transitions(1L, caller)).isEmpty();
        assertThat(service.pauses(1L, caller)).isEmpty();
    }

    private static void assertForbidden(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    private static TicketCaller caller(String userId, String... roles) {
        return new TicketCaller(userId, "tester", Set.of(roles), null);
    }

    private static Ticket ticket(String requesterId) {
        Ticket ticket = new Ticket();
        ticket.setRequesterId(requesterId);
        return ticket;
    }

    private static TicketSearchCriteria criteria(Boolean needsEscalation, TicketSortField field) {
        return new TicketSearchCriteria(null, null, null, null, needsEscalation, null,
                field, Sort.Direction.ASC, 0, 20);
    }
}

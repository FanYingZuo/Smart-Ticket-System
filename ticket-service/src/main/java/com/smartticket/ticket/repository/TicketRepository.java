package com.smartticket.ticket.repository;

import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TicketRepository extends JpaRepository<Ticket, Long> {

    List<Ticket> findByStatus(TicketStatus status);

    List<Ticket> findByAssigneeId(Long assigneeId);

    List<Ticket> findByAssignedTeam(String assignedTeam);

    long countByAssigneeIdAndStatusNot(Long assigneeId, TicketStatus status);

    /** 工程師名下指定狀態的工單數（自動分派以 ASSIGNED、PENDING 計未結案）。 */
    /** 補分派用：OPEN 工單，依建單時間由舊到新（同時間依 id）。 */
    List<Ticket> findByStatusOrderByCreatedAtAscIdAsc(TicketStatus status);

    long countByAssigneeIdAndStatusIn(Long assigneeId, java.util.Collection<TicketStatus> statuses);
}

package com.smartticket.ticket.repository;

import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.TicketStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface StatusTransitionRepository extends JpaRepository<StatusTransition, Long> {

    List<StatusTransition> findByTicketIdOrderByChangedAtAsc(Long ticketId);

    /** 轉移歷程查詢用：由舊到新，同時間依 id，順序固定。 */
    List<StatusTransition> findByTicketIdOrderByChangedAtAscIdAsc(Long ticketId);

    /** 該工單最近一次轉入指定狀態的紀錄。 */
    Optional<StatusTransition> findFirstByTicketIdAndToStatusOrderByChangedAtDesc(
            Long ticketId, TicketStatus toStatus);
}

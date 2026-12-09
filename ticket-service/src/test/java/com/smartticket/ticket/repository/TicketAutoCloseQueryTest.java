package com.smartticket.ticket.repository;

import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 7 天自動結案的候選查詢（{@link TicketRepository#findAutoCloseCandidateIds}）：
 * 目前為 RESOLVED，且歷程中最近一次轉為 RESOLVED 的時間嚴格早於 cutoff；依該時間由舊到新，同時間依 id。
 * 只用 JPQL，這裡在 H2 上驗證語意；MySQL 上使用同一份標準 JPQL（JOIN、GROUP BY、HAVING、MAX、ORDER BY 聚合）。
 */
@DataJpaTest
class TicketAutoCloseQueryTest {

    private static final LocalDateTime CUTOFF = LocalDateTime.of(2026, 12, 2, 10, 0, 0, 123_456_000);

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private EntityManager em;

    private Ticket ticket(TicketStatus status) {
        Ticket ticket = new Ticket();
        ticket.setTitle("測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId("requester-under-test");
        ticket.setStatus(status);
        ticket.setCreatedAt(CUTOFF.minusDays(30));
        return ticket;
    }

    private void history(Ticket ticket, TicketStatus from, TicketStatus to, LocalDateTime at) {
        StatusTransition transition = new StatusTransition();
        transition.setTicket(ticket);
        transition.setFromStatus(from);
        transition.setToStatus(to);
        transition.setChangedBy("tester");
        transition.setChangedAt(at);
        ticket.getStatusTransitions().add(transition);
    }

    /** 建立 RESOLVED 工單，歷程有一筆轉為 RESOLVED 的紀錄。 */
    private Long resolvedAt(LocalDateTime resolvedAt) {
        Ticket ticket = ticket(TicketStatus.RESOLVED);
        history(ticket, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, resolvedAt);
        return save(ticket);
    }

    private Long save(Ticket ticket) {
        Long id = ticketRepository.save(ticket).getId();
        em.flush();
        em.clear();
        return id;
    }

    private List<Long> candidates() {
        return ticketRepository.findAutoCloseCandidateIds(CUTOFF);
    }

    @Test
    void resolvedTimeStrictlyBeforeCutoff_isSelected() {
        Long id = resolvedAt(CUTOFF.minus(1, ChronoUnit.MICROS));

        assertThat(candidates()).containsExactly(id);
    }

    @Test
    void resolvedTimeExactlyAtCutoff_isNotSelected() {
        resolvedAt(CUTOFF);

        assertThat(candidates()).isEmpty();
    }

    @Test
    void resolvedTimeAfterCutoff_isNotSelected() {
        resolvedAt(CUTOFF.plus(1, ChronoUnit.MICROS));

        assertThat(candidates()).isEmpty();
    }

    @Test
    void onlyResolvedStatus_isSelected_evenWithOldResolvedHistory() {
        LocalDateTime old = CUTOFF.minusDays(5);
        for (TicketStatus status : List.of(TicketStatus.OPEN, TicketStatus.ASSIGNED, TicketStatus.PENDING,
                TicketStatus.CLOSED)) {
            Ticket ticket = ticket(status);
            history(ticket, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, old);
            save(ticket);
        }
        Long resolved = resolvedAt(old);

        assertThat(candidates()).containsExactly(resolved);
    }

    /** 重開後再次 Resolved：歷程有兩筆，以最近一次為準，不能拿較早那筆。 */
    @Test
    void usesLatestResolvedRecord_whenResolvedMoreThanOnce() {
        Ticket recentlyResolvedAgain = ticket(TicketStatus.RESOLVED);
        history(recentlyResolvedAgain, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, CUTOFF.minusDays(3));
        history(recentlyResolvedAgain, TicketStatus.RESOLVED, TicketStatus.ASSIGNED, CUTOFF.minusDays(2));
        history(recentlyResolvedAgain, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, CUTOFF.plusHours(1));
        save(recentlyResolvedAgain);

        Ticket bothOld = ticket(TicketStatus.RESOLVED);
        history(bothOld, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, CUTOFF.minusDays(4));
        history(bothOld, TicketStatus.RESOLVED, TicketStatus.ASSIGNED, CUTOFF.minusDays(3));
        history(bothOld, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, CUTOFF.minus(1, ChronoUnit.MICROS));
        Long bothOldId = save(bothOld);

        assertThat(candidates()).containsExactly(bothOldId);
    }

    /** 只看「轉為 RESOLVED」的紀錄：之後較新的其他轉移（例如指派）不影響判斷。 */
    @Test
    void ignoresNewerTransitionsToOtherStatuses() {
        Ticket ticket = ticket(TicketStatus.RESOLVED);
        history(ticket, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, CUTOFF.minusDays(8));
        history(ticket, TicketStatus.OPEN, TicketStatus.ASSIGNED, CUTOFF.plusDays(1));
        Long id = save(ticket);

        assertThat(candidates()).containsExactly(id);
    }

    /** 其他工單的 Resolved 紀錄不會影響這一張。 */
    @Test
    void doesNotMixHistoriesOfDifferentTickets() {
        Long oldOne = resolvedAt(CUTOFF.minusDays(9));
        resolvedAt(CUTOFF.plusDays(1));

        assertThat(candidates()).containsExactly(oldOne);
    }

    /** 資料不一致：RESOLVED 但歷程沒有任何轉為 RESOLVED 的紀錄（或完全沒有歷程）→ 不選。 */
    @Test
    void resolvedWithoutResolvedHistory_isNotSelected() {
        Ticket noHistory = ticket(TicketStatus.RESOLVED);
        save(noHistory);
        Ticket otherHistoryOnly = ticket(TicketStatus.RESOLVED);
        history(otherHistoryOnly, TicketStatus.OPEN, TicketStatus.ASSIGNED, CUTOFF.minusDays(9));
        save(otherHistoryOnly);

        assertThat(candidates()).isEmpty();
    }

    @Test
    void orderedByResolvedTimeOldestFirst_thenById() {
        Long newest = resolvedAt(CUTOFF.minusHours(1));
        Long oldest = resolvedAt(CUTOFF.minusDays(3));
        Long tieFirst = resolvedAt(CUTOFF.minusDays(1));
        Long tieSecond = resolvedAt(CUTOFF.minusDays(1));

        assertThat(candidates()).containsExactly(oldest, tieFirst, tieSecond, newest);
    }

    @Test
    void ticketWithMultipleResolvedRecords_appearsOnlyOnce() {
        Ticket ticket = ticket(TicketStatus.RESOLVED);
        history(ticket, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, CUTOFF.minusDays(9));
        history(ticket, TicketStatus.RESOLVED, TicketStatus.ASSIGNED, CUTOFF.minusDays(8));
        history(ticket, TicketStatus.ASSIGNED, TicketStatus.RESOLVED, CUTOFF.minusDays(7));
        Long id = save(ticket);

        assertThat(candidates()).containsExactly(id);
    }
}

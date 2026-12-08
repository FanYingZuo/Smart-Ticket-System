package com.smartticket.ticket.entity;

import com.smartticket.ticket.config.JpaAuditingConfig;
import com.smartticket.ticket.repository.TicketRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * tickets.updated_at 由 JPA Auditing 維護，時間取注入的 Clock（Asia/Taipei）；
 * created_at 仍由建單服務指定，不被 Auditing 覆寫（architecture.md 第 10 節、6.5）。
 */
@DataJpaTest
@Import({JpaAuditingConfig.class, TicketAuditingTest.AuditingClockConfig.class})
class TicketAuditingTest {

    /** 2026-12-08 10:00 Asia/Taipei，即 02:00Z。 */
    private static final Instant T0 = Instant.parse("2026-12-08T02:00:00Z");

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private EntityManager em;

    @Autowired
    private MutableClock clock;

    @BeforeEach
    void resetClock() {
        clock.set(T0);
    }

    @Test
    void insert_setsUpdatedAtFromClockInAsiaTaipei_andKeepsCreatedAtGivenByCaller() {
        // 建單服務指定的 created_at 與 Clock 不同，驗證不被 Auditing 覆寫
        LocalDateTime createdAt = LocalDateTime.of(2026, 12, 1, 9, 0);
        Ticket ticket = newTicket(createdAt);

        Long id = ticketRepository.saveAndFlush(ticket).getId();
        em.clear();

        Ticket reloaded = ticketRepository.findById(id).orElseThrow();
        assertThat(reloaded.getCreatedAt()).isEqualTo(createdAt);
        assertThat(reloaded.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 12, 8, 10, 0));
    }

    @Test
    void update_refreshesUpdatedAt_andNeverChangesCreatedAt() {
        LocalDateTime createdAt = LocalDateTime.of(2026, 12, 1, 9, 0);
        Ticket ticket = ticketRepository.saveAndFlush(newTicket(createdAt));
        Long id = ticket.getId();

        clock.set(Instant.parse("2026-12-08T03:30:00Z")); // Taipei 11:30
        ticket.setStatus(TicketStatus.ASSIGNED);
        ticketRepository.saveAndFlush(ticket);
        em.clear();

        Ticket reloaded = ticketRepository.findById(id).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(reloaded.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 12, 8, 11, 30));
        assertThat(reloaded.getCreatedAt()).isEqualTo(createdAt);
    }

    @Test
    void jevResultBatchUpdate_doesNotTouchUpdatedAtOrVersion() {
        Ticket ticket = ticketRepository.saveAndFlush(newTicket(LocalDateTime.of(2026, 12, 1, 9, 0)));
        Long id = ticket.getId();
        em.clear();
        Ticket before = ticketRepository.findById(id).orElseThrow();
        LocalDateTime updatedAtBefore = before.getUpdatedAt();
        Long versionBefore = before.getVersion();
        em.clear();

        clock.set(Instant.parse("2026-12-08T05:00:00Z"));
        int rows = ticketRepository.updateJevResult(id, true, false,
                new BigDecimal("3.50"), new BigDecimal("4.00"), new BigDecimal("2.00"));
        em.clear();

        assertThat(rows).isEqualTo(1);
        Ticket after = ticketRepository.findById(id).orElseThrow();
        // 批次 UPDATE 不觸發 Auditing 回呼，updated_at 與 version 維持原值
        assertThat(after.getUpdatedAt()).isEqualTo(updatedAtBefore);
        assertThat(after.getVersion()).isEqualTo(versionBefore);
        assertThat(after.getDifficultyScore()).isEqualByComparingTo("3.50");
    }

    private static Ticket newTicket(LocalDateTime createdAt) {
        Ticket ticket = new Ticket();
        ticket.setTitle("稽核測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setRequesterId("requester-under-test");
        ticket.setStatus(TicketStatus.OPEN);
        ticket.setCreatedAt(createdAt);
        return ticket;
    }

    /** 可隨測試調整的時鐘，取值時範圍固定為 Asia/Taipei。 */
    static final class MutableClock extends Clock {

        private final ZoneId zone;
        private Instant instant;

        MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class AuditingClockConfig {

        @Bean
        @Primary
        MutableClock auditingTestClock() {
            return new MutableClock(T0, ZoneId.of("Asia/Taipei"));
        }
    }
}

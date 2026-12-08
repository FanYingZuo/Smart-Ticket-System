package com.smartticket.dashboard.repository;

import com.smartticket.dashboard.entity.TicketSlaView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** 讀取模型的聚合查詢（architecture.md 8.4、9.5），以 H2 的資料表驗證。 */
@DataJpaTest
class TicketSlaViewRepositoryTest {

    @Autowired
    private TicketSlaViewRepository repository;

    @BeforeEach
    void seed() {
        // 工單 1：P1 已回應未違約、已解決；工單 2：P1 已回應違約、未解決；工單 3：P2 建單於 12-03 09:00
        repository.saveAndFlush(view(1L, "P1", "CLOSED", 1L, LocalDateTime.of(2026, 12, 1, 10, 0),
                LocalDateTime.of(2026, 12, 1, 10, 30), false, LocalDateTime.of(2026, 12, 1, 12, 0), false));
        repository.saveAndFlush(view(2L, "P1", "ASSIGNED", 1L, LocalDateTime.of(2026, 12, 2, 10, 0),
                LocalDateTime.of(2026, 12, 2, 10, 30), true, null, null));
        repository.saveAndFlush(view(3L, "P2", "PENDING", 2L, LocalDateTime.of(2026, 12, 3, 9, 0),
                null, null, null, null));
        // 工單 4：OPEN 無工程師；工單 5：CLOSED、工程師 9（沒有未結案工單）
        repository.saveAndFlush(view(4L, "P2", "OPEN", null, LocalDateTime.of(2026, 12, 4, 0, 0),
                null, null, null, null));
        repository.saveAndFlush(view(5L, "P3", "CLOSED", 9L, LocalDateTime.of(2026, 12, 4, 1, 0),
                null, null, null, null));
    }

    private static TicketSlaView view(Long id, String priority, String status, Long assignee,
                                      LocalDateTime created, LocalDateTime responded, Boolean responseBreached,
                                      LocalDateTime resolved, Boolean resolutionBreached) {
        return new TicketSlaView(id, priority, status, "network", assignee, created, responded, resolved,
                responseBreached, resolutionBreached, 1L, LocalDateTime.of(2026, 12, 8, 12, 0));
    }

    @Test
    void countsByPriorityWithoutRange() {
        Map<String, SlaCountRow> byPriority = repository.countSla(null, null).stream()
                .collect(Collectors.toMap(SlaCountRow::getPriority, row -> row));

        SlaCountRow p1 = byPriority.get("P1");
        assertThat(p1.getResponseTotal()).isEqualTo(2L);
        assertThat(p1.getResponseMet()).isEqualTo(1L);
        assertThat(p1.getResolutionTotal()).isEqualTo(1L);
        assertThat(p1.getResolutionMet()).isEqualTo(1L);
        SlaCountRow p2 = byPriority.get("P2");
        assertThat(p2.getResponseTotal()).isZero();
        assertThat(p2.getResolutionTotal()).isZero();
        // 工單 5 為 P3 且未回應、未解決：仍會出現，計數為 0
        SlaCountRow p3 = byPriority.get("P3");
        assertThat(p3.getResponseTotal()).isZero();
        assertThat(p3.getResolutionTotal()).isZero();
        assertThat(byPriority).hasSize(3);
    }

    @Test
    void rangeUsesCreatedAtWithFromInclusiveAndToExclusive() {
        // [12-02 10:00, 12-03 09:00)：只有工單 2
        List<SlaCountRow> rows = repository.countSla(LocalDateTime.of(2026, 12, 2, 10, 0),
                LocalDateTime.of(2026, 12, 3, 9, 0));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getPriority()).isEqualTo("P1");
        assertThat(rows.get(0).getResponseTotal()).isEqualTo(1L);
        assertThat(rows.get(0).getResponseMet()).isZero();
    }

    @Test
    void openTicketsGroupedByAssigneeExcludeClosedAndUnassigned() {
        List<EngineerLoadRow> rows = repository.countOpenByAssignee("ASSIGNED", "PENDING");

        Map<Long, EngineerLoadRow> byAssignee = rows.stream()
                .collect(Collectors.toMap(EngineerLoadRow::getAssigneeId, row -> row));
        assertThat(byAssignee).containsOnlyKeys(1L, 2L);
        assertThat(byAssignee.get(1L).getAssignedCount()).isEqualTo(1L);
        assertThat(byAssignee.get(1L).getPendingCount()).isZero();
        assertThat(byAssignee.get(2L).getPendingCount()).isEqualTo(1L);
    }
}

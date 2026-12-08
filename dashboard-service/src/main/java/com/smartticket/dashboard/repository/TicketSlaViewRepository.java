package com.smartticket.dashboard.repository;

import com.smartticket.dashboard.entity.TicketSlaView;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface TicketSlaViewRepository extends JpaRepository<TicketSlaView, Long> {

    /**
     * 依優先級彙總 SLA 計數（architecture.md 9.5）。
     * 回應分母：responded_at 不為 NULL；分子：其中 response_breached = false。
     * 解決分母：resolved_at 不為 NULL；分子：其中 resolution_breached = false。
     * 期間篩選依 created_at：from 含、to 不含；未指定（null）表示不限。
     */
    @Query("""
            select v.priority as priority,
                   count(v.respondedAt) as responseTotal,
                   count(case when v.respondedAt is not null and v.responseBreached = false then 1 end) as responseMet,
                   count(v.resolvedAt) as resolutionTotal,
                   count(case when v.resolvedAt is not null and v.resolutionBreached = false then 1 end) as resolutionMet
            from TicketSlaView v
            where (:from is null or v.createdAt >= :from)
              and (:to is null or v.createdAt < :to)
            group by v.priority
            """)
    List<SlaCountRow> countSla(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /**
     * 依工程師彙總未結案工單（狀態為 assigned 或 pending）。沒有未結案工單的工程師不會出現在結果中。
     */
    @Query("""
            select v.assigneeId as assigneeId,
                   count(case when v.status = :assigned then 1 end) as assignedCount,
                   count(case when v.status = :pending then 1 end) as pendingCount
            from TicketSlaView v
            where v.assigneeId is not null
              and v.status in (:assigned, :pending)
            group by v.assigneeId
            """)
    List<EngineerLoadRow> countOpenByAssignee(@Param("assigned") String assigned,
                                              @Param("pending") String pending);
}

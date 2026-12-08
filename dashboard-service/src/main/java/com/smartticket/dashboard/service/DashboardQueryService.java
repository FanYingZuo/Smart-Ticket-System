package com.smartticket.dashboard.service;

import com.smartticket.dashboard.dto.EngineerLoad;
import com.smartticket.dashboard.dto.EngineerLoadResponse;
import com.smartticket.dashboard.dto.SlaReportResponse;
import com.smartticket.dashboard.dto.SlaStats;
import com.smartticket.dashboard.repository.EngineerLoadRow;
import com.smartticket.dashboard.repository.SlaCountRow;
import com.smartticket.dashboard.repository.TicketSlaViewRepository;
import com.smartticket.dashboard.security.DashboardCaller;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 統計查詢（architecture.md 9.5）。只讀本服務的 ticket_sla_views，不呼叫 ticket-service。
 * 權限一律先檢查 ADMIN（見 {@link DashboardCaller#requireAdmin()}）。
 */
@Service
public class DashboardQueryService {

    /** SLA 報表列出的優先級，依序排列 */
    static final List<String> PRIORITIES = List.of("P1", "P2", "P3");
    static final String ASSIGNED = "ASSIGNED";
    static final String PENDING = "PENDING";
    /** 比率的小數位數（四捨五入，HALF_UP） */
    static final int RATE_SCALE = 4;

    /** 工程師負載排序：total 由多到少，同數量時 assigneeId 由小到大。 */
    private static final Comparator<EngineerLoad> LOAD_ORDER = Comparator
            .comparingLong(EngineerLoad::total).reversed()
            .thenComparingLong(EngineerLoad::assigneeId);

    private final TicketSlaViewRepository repository;

    public DashboardQueryService(TicketSlaViewRepository repository) {
        this.repository = repository;
    }

    /**
     * SLA 達成率。期間依工單 created_at 篩選，from 含、to 不含；null 表示不限。
     */
    @Transactional(readOnly = true)
    public SlaReportResponse sla(LocalDateTime from, LocalDateTime to, DashboardCaller caller) {
        caller.requireAdmin();
        Map<String, Counts> byPriority = new HashMap<>();
        Counts overall = Counts.ZERO;
        for (SlaCountRow row : repository.countSla(from, to)) {
            Counts counts = Counts.of(row);
            byPriority.merge(row.getPriority(), counts, Counts::plus);
            overall = overall.plus(counts);
        }
        List<SlaStats> priorities = PRIORITIES.stream()
                .map(priority -> stats(priority, byPriority.getOrDefault(priority, Counts.ZERO)))
                .toList();
        return new SlaReportResponse(from, to, priorities, stats(null, overall));
    }

    /** 工程師負載：只計 ASSIGNED、PENDING；沒有未結案工單的工程師不列出。 */
    @Transactional(readOnly = true)
    public EngineerLoadResponse engineerLoad(DashboardCaller caller) {
        caller.requireAdmin();
        List<EngineerLoad> engineers = repository.countOpenByAssignee(ASSIGNED, PENDING).stream()
                .map(DashboardQueryService::load)
                .sorted(LOAD_ORDER)
                .toList();
        return new EngineerLoadResponse(engineers);
    }

    private static EngineerLoad load(EngineerLoadRow row) {
        return EngineerLoad.of(row.getAssigneeId(), row.getAssignedCount(), row.getPendingCount());
    }

    private static SlaStats stats(String priority, Counts counts) {
        return new SlaStats(
                priority,
                counts.responseTotal(),
                counts.responseMet(),
                rate(counts.responseMet(), counts.responseTotal()),
                counts.resolutionTotal(),
                counts.resolutionMet(),
                rate(counts.resolutionMet(), counts.resolutionTotal()));
    }

    /** 達成率 = met / total，四捨五入到小數 4 位；分母為 0 時為 null。 */
    static BigDecimal rate(long met, long total) {
        if (total == 0) {
            return null;
        }
        return BigDecimal.valueOf(met).divide(BigDecimal.valueOf(total), RATE_SCALE, RoundingMode.HALF_UP);
    }

    /** 一組分母與分子的計數。 */
    private record Counts(long responseTotal, long responseMet, long resolutionTotal, long resolutionMet) {

        static final Counts ZERO = new Counts(0, 0, 0, 0);

        static Counts of(SlaCountRow row) {
            return new Counts(row.getResponseTotal(), row.getResponseMet(),
                    row.getResolutionTotal(), row.getResolutionMet());
        }

        Counts plus(Counts other) {
            return new Counts(responseTotal + other.responseTotal, responseMet + other.responseMet,
                    resolutionTotal + other.resolutionTotal, resolutionMet + other.resolutionMet);
        }
    }
}

package com.smartticket.dashboard.service;

import com.smartticket.dashboard.dto.EngineerLoadResponse;
import com.smartticket.dashboard.dto.SlaReportResponse;
import com.smartticket.dashboard.dto.SlaStats;
import com.smartticket.dashboard.exception.BusinessException;
import com.smartticket.dashboard.exception.ErrorCode;
import com.smartticket.dashboard.repository.EngineerLoadRow;
import com.smartticket.dashboard.repository.SlaCountRow;
import com.smartticket.dashboard.repository.TicketSlaViewRepository;
import com.smartticket.dashboard.security.DashboardCaller;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** SLA 計算與工程師負載（architecture.md 9.5）。 */
class DashboardQueryServiceTest {

    private static final DashboardCaller ADMIN = new DashboardCaller(Set.of("ADMIN"));

    private TicketSlaViewRepository repository;
    private DashboardQueryService service;

    @BeforeEach
    void setUp() {
        repository = mock(TicketSlaViewRepository.class);
        service = new DashboardQueryService(repository);
    }

    private static SlaCountRow slaRow(String priority, long responseTotal, long responseMet,
                                      long resolutionTotal, long resolutionMet) {
        SlaCountRow row = mock(SlaCountRow.class);
        when(row.getPriority()).thenReturn(priority);
        when(row.getResponseTotal()).thenReturn(responseTotal);
        when(row.getResponseMet()).thenReturn(responseMet);
        when(row.getResolutionTotal()).thenReturn(resolutionTotal);
        when(row.getResolutionMet()).thenReturn(resolutionMet);
        return row;
    }

    private static EngineerLoadRow loadRow(long assigneeId, long assigned, long pending) {
        EngineerLoadRow row = mock(EngineerLoadRow.class);
        when(row.getAssigneeId()).thenReturn(assigneeId);
        when(row.getAssignedCount()).thenReturn(assigned);
        when(row.getPendingCount()).thenReturn(pending);
        return row;
    }

    // ---- 比率 ----

    @Test
    void rateIsRoundedHalfUpToFourDecimals() {
        // 1/32 = 0.03125，HALF_UP 取 0.0313
        assertThat(DashboardQueryService.rate(1, 32)).isEqualByComparingTo("0.0313");
        assertThat(DashboardQueryService.rate(2, 3)).isEqualByComparingTo("0.6667");
        assertThat(DashboardQueryService.rate(1, 3)).isEqualByComparingTo("0.3333");
        assertThat(DashboardQueryService.rate(3, 3)).isEqualByComparingTo("1.0000");
        assertThat(DashboardQueryService.rate(0, 5)).isEqualByComparingTo("0.0000");
        assertThat(DashboardQueryService.rate(1, 32).scale()).isEqualTo(4);
    }

    @Test
    void zeroDenominatorGivesNullRate() {
        assertThat(DashboardQueryService.rate(0, 0)).isNull();
    }

    // ---- SLA ----

    @Test
    void slaReport_listsP1ToP3InOrderWithZeroRowsAndSumsOverall() {
        LocalDateTime from = LocalDateTime.of(2026, 12, 1, 0, 0);
        LocalDateTime to = LocalDateTime.of(2026, 12, 31, 0, 0);
        // 故意以 P3 在前的順序回傳，報表仍須依 P1、P2、P3 排列
        SlaCountRow rowP3 = slaRow("P3", 1, 1, 1, 0);
        SlaCountRow rowP1 = slaRow("P1", 2, 1, 1, 1);
        when(repository.countSla(from, to)).thenReturn(List.of(rowP3, rowP1));

        SlaReportResponse report = service.sla(from, to, ADMIN);

        assertThat(report.from()).isEqualTo(from);
        assertThat(report.to()).isEqualTo(to);
        assertThat(report.priorities()).extracting(SlaStats::priority).containsExactly("P1", "P2", "P3");
        SlaStats p1 = report.priorities().get(0);
        assertThat(p1.responseTotal()).isEqualTo(2);
        assertThat(p1.responseMet()).isEqualTo(1);
        assertThat(p1.responseRate()).isEqualByComparingTo("0.5000");
        assertThat(p1.resolutionRate()).isEqualByComparingTo("1.0000");
        // P2 沒有工單：分母為 0，比率為 null
        SlaStats p2 = report.priorities().get(1);
        assertThat(p2.responseTotal()).isZero();
        assertThat(p2.responseRate()).isNull();
        assertThat(p2.resolutionRate()).isNull();
        SlaStats p3 = report.priorities().get(2);
        assertThat(p3.resolutionRate()).isEqualByComparingTo("0.0000");
        // 整體不含 priority，數字為各優先級相加
        assertThat(report.overall().priority()).isNull();
        assertThat(report.overall().responseTotal()).isEqualTo(3);
        assertThat(report.overall().responseMet()).isEqualTo(2);
        assertThat(report.overall().responseRate()).isEqualByComparingTo("0.6667");
        assertThat(report.overall().resolutionTotal()).isEqualTo(2);
        assertThat(report.overall().resolutionMet()).isEqualTo(1);
        assertThat(report.overall().resolutionRate()).isEqualByComparingTo("0.5000");
        verify(repository).countSla(from, to);
    }

    @Test
    void slaReport_withNoTicketsHasNullOverallRates() {
        when(repository.countSla(null, null)).thenReturn(List.of());

        SlaReportResponse report = service.sla(null, null, ADMIN);

        assertThat(report.from()).isNull();
        assertThat(report.priorities()).hasSize(3);
        assertThat(report.overall().responseRate()).isNull();
        assertThat(report.overall().resolutionRate()).isNull();
    }

    @Test
    void slaReport_requiresAdmin() {
        assertThatThrownBy(() -> service.sla(null, null, new DashboardCaller(Set.of("ENGINEER"))))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        verifyNoInteractions(repository);
    }

    // ---- 工程師負載 ----

    @Test
    void engineerLoad_sortsByTotalDescThenAssigneeIdAsc() {
        EngineerLoadRow engineer2 = loadRow(2, 0, 1);   // total 1
        EngineerLoadRow engineer1 = loadRow(1, 1, 0);   // total 1
        EngineerLoadRow engineer3 = loadRow(3, 1, 1);   // total 2
        when(repository.countOpenByAssignee(anyString(), anyString()))
                .thenReturn(List.of(engineer2, engineer1, engineer3));

        EngineerLoadResponse response = service.engineerLoad(ADMIN);

        assertThat(response.engineers()).extracting(e -> e.assigneeId()).containsExactly(3L, 1L, 2L);
        assertThat(response.engineers().get(0).assignedCount()).isEqualTo(1);
        assertThat(response.engineers().get(0).pendingCount()).isEqualTo(1);
        assertThat(response.engineers().get(0).total()).isEqualTo(2);
        verify(repository).countOpenByAssignee(DashboardQueryService.ASSIGNED, DashboardQueryService.PENDING);
    }

    @Test
    void engineerLoad_emptyWhenNoOpenTickets() {
        when(repository.countOpenByAssignee(anyString(), anyString())).thenReturn(List.of());

        assertThat(service.engineerLoad(ADMIN).engineers()).isEmpty();
    }

    @Test
    void engineerLoad_requiresAdmin() {
        assertThatThrownBy(() -> service.engineerLoad(new DashboardCaller(Set.of("ADMIN", "ENGINEER"))))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void rateTypeIsBigDecimal() {
        assertThat(DashboardQueryService.rate(1, 2)).isInstanceOf(BigDecimal.class);
    }
}

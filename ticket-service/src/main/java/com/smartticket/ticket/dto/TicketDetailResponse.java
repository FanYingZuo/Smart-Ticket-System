package com.smartticket.ticket.dto;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 工單查詢回應，清單項目與詳情相同（architecture.md 9.1）。不含關聯集合與樂觀鎖版本。
 *
 * @param jev Jev 的分數與標記，展開在同一層。為 null 時五個欄位整個不出現（呼叫者無權查看）；
 *            有值時欄位一定出現，欄位值 null 表示未判斷（6.5）
 */
public record TicketDetailResponse(
        Long id,
        String title,
        String description,
        String category,
        Priority priority,
        TicketStatus status,
        String suggestedTeam,
        String assignedTeam,
        Long assigneeId,
        String requesterId,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        LocalDateTime responseDueAt,
        LocalDateTime resolutionDueAt,
        LocalDateTime respondedAt,
        LocalDateTime resolvedAt,
        Long pausedMinutes,
        Boolean responseBreached,
        Boolean resolutionBreached,
        @JsonUnwrapped JevResult jev) {

    public record JevResult(
            Boolean needsEscalation,
            Boolean securityIncident,
            BigDecimal difficultyScore,
            BigDecimal urgencyScore,
            BigDecimal impactScore) {
    }

    public static TicketDetailResponse from(Ticket ticket, boolean includeJevResult) {
        return new TicketDetailResponse(
                ticket.getId(),
                ticket.getTitle(),
                ticket.getDescription(),
                ticket.getCategory(),
                ticket.getPriority(),
                ticket.getStatus(),
                ticket.getSuggestedTeam(),
                ticket.getAssignedTeam(),
                ticket.getAssigneeId(),
                ticket.getRequesterId(),
                ticket.getCreatedAt(),
                ticket.getUpdatedAt(),
                ticket.getResponseDueAt(),
                ticket.getResolutionDueAt(),
                ticket.getRespondedAt(),
                ticket.getResolvedAt(),
                ticket.getPausedMinutes(),
                ticket.getResponseBreached(),
                ticket.getResolutionBreached(),
                includeJevResult
                        ? new JevResult(
                                ticket.getNeedsEscalation(),
                                ticket.getSecurityIncident(),
                                ticket.getDifficultyScore(),
                                ticket.getUrgencyScore(),
                                ticket.getImpactScore())
                        : null);
    }
}

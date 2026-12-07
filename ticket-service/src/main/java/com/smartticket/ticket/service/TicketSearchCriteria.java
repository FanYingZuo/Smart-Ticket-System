package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.TicketStatus;
import org.springframework.data.domain.Sort;

/**
 * 已通過格式驗證的工單清單查詢條件。篩選欄位為 null 表示不篩選。
 *
 * @param page 頁碼，從 0 起算
 * @param size 每頁筆數
 */
public record TicketSearchCriteria(
        TicketStatus status,
        Priority priority,
        String assignedTeam,
        Long assigneeId,
        Boolean needsEscalation,
        Boolean securityIncident,
        TicketSortField sortField,
        Sort.Direction direction,
        int page,
        int size) {
}

package com.smartticket.ticket.event;

import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;

import java.time.LocalDateTime;

/**
 * 事件內附帶的工單快照（architecture.md 9.6）：供 dashboard-service 做 CQRS 投影。
 * 不含 title、description（事件本身不帶這兩個欄位，log 亦不輸出）。
 * <p>
 * {@code version} 必須是交易提交後的值（architecture.md 6.5）：{@code @Version} 在提交時 flush 才遞增，
 * 因此 {@link #from(Ticket)} 須在提交之後（TransactionSynchronization#afterCommit）呼叫，
 * 不可在交易內組出後再發布。
 */
public record TicketSnapshot(
        Priority priority,
        TicketStatus status,
        String assignedTeam,
        Long assigneeId,
        LocalDateTime createdAt,
        LocalDateTime respondedAt,
        LocalDateTime resolvedAt,
        Boolean responseBreached,
        Boolean resolutionBreached,
        Long version) {

    /** 由受管實體取得快照；須於交易提交之後呼叫（見類別說明）。 */
    public static TicketSnapshot from(Ticket ticket) {
        return new TicketSnapshot(
                ticket.getPriority(),
                ticket.getStatus(),
                ticket.getAssignedTeam(),
                ticket.getAssigneeId(),
                ticket.getCreatedAt(),
                ticket.getRespondedAt(),
                ticket.getResolvedAt(),
                ticket.getResponseBreached(),
                ticket.getResolutionBreached(),
                ticket.getVersion());
    }
}

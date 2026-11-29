package com.smartticket.ticket.dto;

import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;

import java.time.LocalDateTime;

/** 工單回應。只列出需要對外的欄位，不含關聯集合與樂觀鎖版本。 */
public record TicketResponse(
        Long id,
        String title,
        String description,
        String category,
        Priority priority,
        TicketStatus status,
        String assignedTeam,
        Long assigneeId,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    public static TicketResponse from(Ticket ticket) {
        return new TicketResponse(
                ticket.getId(),
                ticket.getTitle(),
                ticket.getDescription(),
                ticket.getCategory(),
                ticket.getPriority(),
                ticket.getStatus(),
                ticket.getAssignedTeam(),
                ticket.getAssigneeId(),
                ticket.getCreatedAt(),
                ticket.getUpdatedAt());
    }
}

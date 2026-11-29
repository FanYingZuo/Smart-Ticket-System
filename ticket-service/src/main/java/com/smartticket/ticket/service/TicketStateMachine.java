package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.TicketStatus;

import java.util.Set;

/** 五狀態機的允許轉移表（architecture.md 3.2）。轉到相同狀態一律不允許。 */
final class TicketStateMachine {

    private TicketStateMachine() {
    }

    static boolean canTransition(TicketStatus from, TicketStatus to) {
        return allowedNext(from).contains(to);
    }

    // switch expression 必須涵蓋所有 enum 值，新增狀態卻漏了規則時會編譯失敗
    private static Set<TicketStatus> allowedNext(TicketStatus from) {
        return switch (from) {
            case OPEN -> Set.of(TicketStatus.ASSIGNED);
            case ASSIGNED -> Set.of(TicketStatus.PENDING, TicketStatus.RESOLVED);
            case PENDING -> Set.of(TicketStatus.ASSIGNED, TicketStatus.RESOLVED);
            case RESOLVED -> Set.of(TicketStatus.CLOSED, TicketStatus.ASSIGNED);
            case CLOSED -> Set.of();
        };
    }
}

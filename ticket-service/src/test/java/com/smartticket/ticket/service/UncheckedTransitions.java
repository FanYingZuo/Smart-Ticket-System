package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;

/**
 * 僅供 service 套件外的測試呼叫不檢查權限的轉移（例如以此準備資料、模擬系統動作 OPEN -> ASSIGNED）。
 * 正式程式在 service 套件外無法呼叫該方法。
 */
public final class UncheckedTransitions {

    private UncheckedTransitions() {
    }

    public static Ticket apply(TicketTransitionService service, Long ticketId, TicketStatus toStatus,
                               String reason, String changedBy) {
        return service.transitionWithoutPermissionCheck(ticketId, toStatus, reason, changedBy);
    }
}

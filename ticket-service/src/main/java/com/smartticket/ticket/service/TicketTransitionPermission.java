package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;

/**
 * 使用者經 API 轉移工單狀態的權限（architecture.md 3.2、4.1）。
 * 分成兩段，讓呼叫端能在中間檢查轉移是否合法。
 */
final class TicketTransitionPermission {

    private TicketTransitionPermission() {
    }

    /**
     * 呼叫者必須是開單人或負責工程師。須在狀態機檢查之前執行，
     * 訊息不得透露工單的狀態、開單人或負責人。
     */
    static void requireRelated(Ticket ticket, TicketCaller caller) {
        if (!caller.isRequesterOf(ticket) && !caller.isAssignedEngineerOf(ticket)) {
            throw forbidden("沒有權限操作此工單");
        }
    }

    /** 轉移已確認合法後，檢查呼叫者的身分是否可執行該轉移。 */
    static void requireAllowed(Ticket ticket, TicketStatus toStatus, TicketCaller caller) {
        if (ticket.getStatus() == TicketStatus.OPEN && toStatus == TicketStatus.ASSIGNED) {
            throw forbidden("OPEN -> ASSIGNED 是系統動作，不能經 API 執行");
        }
        if (toStatus == TicketStatus.CLOSED) {
            if (!caller.isRequesterOf(ticket)) {
                throw forbidden("只有開單人可以結案");
            }
        } else if (!caller.isAssignedEngineerOf(ticket)) {
            throw forbidden("只有負責工程師可以執行此狀態轉移");
        }
    }

    /** 轉派限負責工程師或管理者；須在檢查工單狀態之前執行，訊息不透露工單內容。 */
    static void requireCanReassign(Ticket ticket, TicketCaller caller) {
        if (!caller.isAdmin() && !caller.isAssignedEngineerOf(ticket)) {
            throw forbidden("沒有權限轉派此工單");
        }
    }

    private static BusinessException forbidden(String message) {
        return new BusinessException(ErrorCode.FORBIDDEN, message);
    }
}

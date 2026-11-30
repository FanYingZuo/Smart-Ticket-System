package com.smartticket.ticket.exception;

import com.smartticket.ticket.web.SafeLogMessage;

/**
 * 工單資料彼此矛盾（資料錯誤）：拒絕操作，以 500 呈現。
 * 訊息由本系統組出，只能放工單 ID、狀態等系統值，不可放使用者輸入值，因為會寫入 log。
 */
public class TicketDataInconsistencyException extends IllegalStateException implements SafeLogMessage {

    public TicketDataInconsistencyException(String message) {
        super(message);
    }
}

package com.smartticket.ticket.exception;

import com.smartticket.ticket.web.SafeLogMessage;

/**
 * 違反業務規則時丟出，帶有回給呼叫端的錯誤碼。
 * 訊息會寫入 log，只能放工單 ID、狀態等系統值，不可放使用者輸入的文字。
 */
public class BusinessException extends RuntimeException implements SafeLogMessage {

    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}

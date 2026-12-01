package com.smartticket.ticket.exception;

import com.smartticket.ticket.web.SafeLogMessage;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 違反業務規則時丟出，帶有回給呼叫端的錯誤碼。
 * 訊息與欄位錯誤訊息會寫入 log，只能放工單 ID、狀態等系統值，不可放使用者輸入的文字。
 */
public class BusinessException extends RuntimeException implements SafeLogMessage {

    private final ErrorCode errorCode;
    private final transient Map<String, String> fieldErrors;

    public BusinessException(ErrorCode errorCode, String message) {
        this(errorCode, message, Map.of());
    }

    /** @param fieldErrors 欄位層級的錯誤訊息（architecture.md 9.3），key 為欄位名稱 */
    public BusinessException(ErrorCode errorCode, String message, Map<String, String> fieldErrors) {
        super(message);
        this.errorCode = errorCode;
        this.fieldErrors = Collections.unmodifiableMap(new LinkedHashMap<>(fieldErrors));
    }

    public Map<String, String> getFieldErrors() {
        return fieldErrors;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}

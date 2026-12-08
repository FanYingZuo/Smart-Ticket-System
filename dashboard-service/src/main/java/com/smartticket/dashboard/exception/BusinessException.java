package com.smartticket.dashboard.exception;

import com.smartticket.dashboard.web.SafeLogMessage;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 違反業務規則或參數不合法時丟出，帶有回給呼叫端的錯誤碼。
 * 訊息與欄位錯誤訊息會寫入 log，只能放系統定義的文字，不可放使用者輸入的值。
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

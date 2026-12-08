package com.smartticket.aiassist.web;

import org.springframework.http.HttpStatus;

/** 回給呼叫端的錯誤。訊息與 logReason 會寫入 log，只能放本系統定義的文字。 */
public class ApiException extends RuntimeException implements SafeLogMessage {

    private final HttpStatus status;
    private final String code;
    private final String logReason;

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, message);
    }

    /** @param logReason 只寫進錯誤紀錄的原因，不回給呼叫端 */
    public ApiException(HttpStatus status, String code, String message, String logReason) {
        super(message);
        this.status = status;
        this.code = code;
        this.logReason = logReason;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public String logReason() {
        return logReason;
    }
}

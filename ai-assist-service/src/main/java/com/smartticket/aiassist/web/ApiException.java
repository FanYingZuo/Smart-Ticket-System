package com.smartticket.aiassist.web;

import org.springframework.http.HttpStatus;

/** 回給呼叫端的錯誤。訊息會寫入 log，只能放本系統定義的文字。 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}

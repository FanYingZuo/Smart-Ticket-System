package com.smartticket.ticket.exception;

import org.springframework.http.HttpStatus;

/** API 錯誤碼與對應的 HTTP 狀態（architecture.md 9.3）。 */
public enum ErrorCode {

    INVALID_STATUS_TRANSITION(HttpStatus.CONFLICT),
    REOPEN_WINDOW_EXPIRED(HttpStatus.CONFLICT),
    CONCURRENT_MODIFICATION(HttpStatus.CONFLICT),
    TICKET_NOT_FOUND(HttpStatus.NOT_FOUND),
    WORK_CLOSURE_NOT_FOUND(HttpStatus.NOT_FOUND),
    WORK_CLOSURE_ALREADY_CANCELLED(HttpStatus.CONFLICT),
    REASSIGNMENT_NOT_ALLOWED(HttpStatus.CONFLICT),
    NO_ASSIGNEE_AVAILABLE(HttpStatus.CONFLICT),
    FORBIDDEN(HttpStatus.FORBIDDEN),
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST);

    private final HttpStatus httpStatus;

    ErrorCode(HttpStatus httpStatus) {
        this.httpStatus = httpStatus;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }
}

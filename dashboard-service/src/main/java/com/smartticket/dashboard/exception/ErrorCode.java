package com.smartticket.dashboard.exception;

import org.springframework.http.HttpStatus;

/** API 錯誤碼與對應的 HTTP 狀態（architecture.md 9.3）。本服務只有讀取 API，沒有狀態衝突類錯誤。 */
public enum ErrorCode {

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

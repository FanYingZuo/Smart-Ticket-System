package com.smartticket.kb.exception;

import org.springframework.http.HttpStatus;

/** API 錯誤碼與對應的 HTTP 狀態（architecture.md 9.3）。401 由驗證層處理，不在此列。 */
public enum ErrorCode {

    ARTICLE_NOT_FOUND(HttpStatus.NOT_FOUND),
    FORBIDDEN(HttpStatus.FORBIDDEN),
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST),
    /** embedding 或 Chroma 不可用（kb-service 搜尋） */
    KB_SEARCH_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE);

    private final HttpStatus httpStatus;

    ErrorCode(HttpStatus httpStatus) {
        this.httpStatus = httpStatus;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }
}

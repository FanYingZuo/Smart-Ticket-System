package com.smartticket.aiassist.config;

/** 模型呼叫失敗。{@link #detail()} 只含 HTTP 狀態碼與例外類別名稱，可安全寫進 log（architecture.md 4.2）。 */
public class ModelCallException extends RuntimeException {

    private final String detail;

    ModelCallException(String detail, Throwable cause) {
        super(detail, cause);
        this.detail = detail;
    }

    public String detail() {
        return detail;
    }
}

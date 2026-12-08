package com.smartticket.dashboard.web;

import jakarta.servlet.http.HttpServletRequest;

/** 錯誤處理端透過 request attribute 把錯誤碼與原因交給 {@link ErrorLogValve}，本身不寫 log。 */
public final class ErrorLogAttributes {

    static final String DETAIL = ErrorLogAttributes.class.getName() + ".detail";
    static final String EXCEPTION = ErrorLogAttributes.class.getName() + ".exception";
    static final String COMMITTED_STATUS = ErrorLogAttributes.class.getName() + ".committedStatus";

    private ErrorLogAttributes() {
    }

    /**
     * @param status 這組說明對應的 HTTP 狀態；最後送出的狀態不同時（例如錯誤回應寫出失敗）不採用
     * @param code   architecture.md 9.3 的錯誤碼，沒有時為 null
     * @param reason 只能是本系統自己定義的訊息，不含使用者輸入值
     */
    public static void describe(HttpServletRequest request, int status, String code, String reason) {
        request.setAttribute(DETAIL, new Detail(status, code, reason));
    }

    record Detail(int status, String code, String reason) {
    }
}

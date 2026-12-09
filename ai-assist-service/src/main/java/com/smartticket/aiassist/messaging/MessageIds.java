package com.smartticket.aiassist.messaging;

import java.util.regex.Pattern;

/**
 * 訊息帶來的識別值（{@code X-Request-Id} header、messageId）在寫入 MDC 或 log 前的格式檢查。
 * 規則與 HTTP 的 request id 相同（architecture.md 4.2）：1–64 個字元，只允許英數字、{@code -}、{@code _}；
 * 不合法的原始值一律丟棄，避免任意內容污染 log。
 */
public final class MessageIds {

    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private MessageIds() {
    }

    /** 合法時回傳原值；null、不是字串或格式不合法時回傳 null。 */
    public static String validOrNull(Object value) {
        return value instanceof String id && VALID_ID.matcher(id).matches() ? id : null;
    }
}

package com.smartticket.dashboard.web;

import java.util.regex.Pattern;

/** 寫入錯誤紀錄前的文字清理。 */
final class LogText {

    /** 單一欄位的長度上限，避免超長路徑塞滿 log */
    private static final int MAX_LENGTH = 1000;
    /** 控制字元（含 CR、LF）與 Unicode 的行、段落分隔字元 */
    private static final Pattern LINE_BREAKING = Pattern.compile("[\\p{Cc}\\x{2028}\\x{2029}]");
    /** 路徑各段的分號參數，含百分比編碼的分號 */
    private static final Pattern PATH_PARAMETERS = Pattern.compile("(?i)(;|%3b)[^/]*");

    private LogText() {
    }

    /** 壓成單行並限制長度，避免偽造 log 行（log injection）。 */
    static String singleLine(String text) {
        if (text == null || text.isEmpty()) {
            return "-";
        }
        String cleaned = LINE_BREAKING.matcher(text).replaceAll("?");
        return cleaned.length() > MAX_LENGTH ? cleaned.substring(0, MAX_LENGTH) + "...(截斷)" : cleaned;
    }

    /** 路徑：去掉查詢參數與各段的分號參數（例如 {@code ;jsessionid=}）。 */
    static String path(String requestUri) {
        if (requestUri == null) {
            return "-";
        }
        int query = requestUri.indexOf('?');
        String path = query < 0 ? requestUri : requestUri.substring(0, query);
        return singleLine(PATH_PARAMETERS.matcher(path).replaceAll(""));
    }
}

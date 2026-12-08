package com.smartticket.dashboard.web;

import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * 將例外轉成可寫入 log 的堆疊文字（architecture.md 4.2）：保留例外類型、完整堆疊、
 * cause 鏈與 suppressed；訊息原文只有 {@link SafeLogMessage} 例外才寫入。
 * SQL 例外另附 SQLState 與錯誤碼（固定代碼，不含輸入值）。
 */
final class SanitizedStackTrace {

    private SanitizedStackTrace() {
    }

    static String format(Throwable thrown) {
        StringBuilder text = new StringBuilder();
        append(text, thrown, "", "", Collections.newSetFromMap(new IdentityHashMap<>()));
        return text.toString().stripTrailing();
    }

    static String sqlCodes(SQLException ex) {
        return "[SQLState=" + LogText.singleLine(ex.getSQLState()) + ", errorCode=" + ex.getErrorCode() + "]";
    }

    private static void append(
            StringBuilder text, Throwable thrown, String caption, String indent, Set<Throwable> seen) {
        text.append(indent).append(caption).append(thrown.getClass().getName());
        if (!seen.add(thrown)) {
            text.append(" [重複參照]\n");
            return;
        }
        if (thrown instanceof SafeLogMessage) {
            text.append(": ").append(LogText.singleLine(thrown.getMessage()));
        }
        if (thrown instanceof SQLException sql) {
            text.append(' ').append(sqlCodes(sql));
        }
        text.append('\n');
        for (StackTraceElement frame : thrown.getStackTrace()) {
            text.append(indent).append("\tat ").append(frame).append('\n');
        }
        for (Throwable suppressed : thrown.getSuppressed()) {
            append(text, suppressed, "Suppressed: ", indent + "\t", seen);
        }
        if (thrown.getCause() != null) {
            append(text, thrown.getCause(), "Caused by: ", indent, seen);
        }
    }
}

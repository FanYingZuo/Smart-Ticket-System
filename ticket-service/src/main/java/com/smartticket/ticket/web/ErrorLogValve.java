package com.smartticket.ticket.web;

import com.smartticket.ticket.logging.LogMarkers;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import org.apache.catalina.AccessLog;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * 錯誤紀錄的唯一寫入點（architecture.md 4.2）：每個 400 以上的回應寫一行，4xx 為 WARN、5xx 為 ERROR。
 *
 * <p>以 engine 層的 {@link AccessLog} 實作：Tomcat 在請求結束時呼叫，此時狀態碼已定案，
 * 涵蓋 error dispatch、async 完成、filter 直接回應，以及未進入 pipeline 就被 Tomcat 拒絕的請求。
 * 不記請求內容、查詢參數與 header。
 */
public class ErrorLogValve extends ValveBase implements AccessLog {

    private static final Logger ERROR_LOG = LoggerFactory.getLogger(ErrorLogValve.class);

    public ErrorLogValve() {
        super(true);
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        getNext().invoke(request, response);
    }

    @Override
    public void log(Request request, Response response, long time) {
        int status = response.getStatus();
        // 容器層的未處理例外。回應已送出後才發生例外時狀態仍可能小於 400，同樣必須留下紀錄
        Throwable unhandled = request.getAttribute(RequestDispatcher.ERROR_EXCEPTION) instanceof Throwable error
                ? error : null;
        if (status < 400 && unhandled == null) {
            return;
        }
        Throwable thrown = unhandled;
        if (thrown == null && request.getAttribute(ErrorLogAttributes.EXCEPTION) instanceof Throwable resolved) {
            thrown = resolved;
        }

        // 本方法在 RequestIdValve 清掉 MDC 之後才被呼叫，需重新放入
        String requestId = RequestIdValve.requestIdOf(request);
        if (requestId != null) {
            MDC.put(RequestIdValve.MDC_KEY, requestId);
        }
        try {
            write(request, status, thrown);
        } finally {
            MDC.remove(RequestIdValve.MDC_KEY);
        }
    }

    private static void write(Request request, int status, Throwable thrown) {
        String code = null;
        String reason;
        if (request.getAttribute(ErrorLogAttributes.DETAIL) instanceof ErrorLogAttributes.Detail detail
                && detail.status() == status) {
            code = detail.code();
            reason = detail.reason();
        } else if (status < 400) {
            reason = "回應送出期間發生未處理的例外";
        } else {
            Throwable safe = findInChain(thrown, SafeLogMessage.class);
            reason = safe != null ? safe.getMessage() : ErrorReasons.of(thrown, status);
        }
        if (status >= 500
                && request.getAttribute(ErrorLogAttributes.COMMITTED_STATUS) instanceof Integer committed
                && committed != status) {
            reason += "（回應已送出，用戶端收到的狀態可能不同）";
        }

        StringBuilder line = new StringBuilder()
                .append(LogText.singleLine(request.getMethod()))
                .append(' ').append(LogText.path(request.getRequestURI()))
                .append(" -> ").append(status);
        if (code != null) {
            line.append(' ').append(code);
        }
        line.append('：').append(LogText.singleLine(reason));
        // 資料庫錯誤即使轉成 4xx（例如併發衝突）也保留錯誤代碼
        if (findInChain(thrown, SQLException.class) instanceof SQLException sql) {
            line.append(' ').append(SanitizedStackTrace.sqlCodes(sql));
        }

        if (status == 401 || status == 403) {
            // 身分驗證與權限的紀錄屬重要層，以 marker 標示（architecture.md 4.2）
            ERROR_LOG.warn(LogMarkers.IMPORTANT, "{}", line);
            return;
        }
        if (status >= 400 && status < 500) {
            ERROR_LOG.warn("{}", line);
            return;
        }
        if (thrown != null) {
            // 不可把 Throwable 交給 logger，否則會印出例外訊息原文
            line.append("；例外類型 ").append(unwrap(thrown).getClass().getName())
                    .append('\n').append(SanitizedStackTrace.format(thrown));
        }
        ERROR_LOG.error("{}", line);
    }

    private static Throwable findInChain(Throwable thrown, Class<?> type) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = thrown; current != null && seen.add(current); current = current.getCause()) {
            if (type.isInstance(current)) {
                return current;
            }
        }
        return null;
    }

    /** 略過 DispatcherServlet 等加上的 ServletException 外層，讓第一行看得出實際的例外類型。 */
    private static Throwable unwrap(Throwable thrown) {
        Throwable current = thrown;
        while (current.getClass() == ServletException.class && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    @Override
    public void setRequestAttributesEnabled(boolean requestAttributesEnabled) {
        // 本紀錄不使用反向代理提供的 request attribute
    }

    @Override
    public boolean getRequestAttributesEnabled() {
        return false;
    }
}

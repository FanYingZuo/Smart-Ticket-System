package com.smartticket.dashboard.web;

import jakarta.servlet.ServletException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.slf4j.MDC;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 為每個請求決定 request id（architecture.md 4.2），寫入回應 header 與 log 的 MDC。
 *
 * <p>使用 engine 層級的 Tomcat Valve 而非 servlet filter：未捕捉例外的
 * "Servlet.service() ... threw exception" log 與 /error 的 error dispatch
 * 都發生在 filter 鏈結束之後，但仍在本 Valve 的範圍內。
 */
public class RequestIdValve extends ValveBase {

    public static final String HEADER_NAME = "X-Request-Id";
    public static final String MDC_KEY = "requestId";

    private static final String ATTRIBUTE_NAME = RequestIdValve.class.getName() + ".requestId";
    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    public RequestIdValve() {
        // 必須宣告支援 async，否則整條 pipeline 的 async 功能會被停用
        super(true);
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        String requestId = resolveRequestId(request);
        response.setHeader(HEADER_NAME, requestId);
        MDC.put(MDC_KEY, requestId);
        try {
            getNext().invoke(request, response);
        } finally {
            // 執行緒會重用，離開前一定要清掉
            MDC.remove(MDC_KEY);
        }
    }

    /** 本 Valve 為請求決定的 id；未進入 pipeline 就被 Tomcat 拒絕的請求為 null。 */
    static String requestIdOf(Request request) {
        return request.getAttribute(ATTRIBUTE_NAME) instanceof String id ? id : null;
    }

    private String resolveRequestId(Request request) {
        // async dispatch 會再次經過本 Valve，沿用第一次決定的 id
        if (request.getAttribute(ATTRIBUTE_NAME) instanceof String existing) {
            return existing;
        }
        String incoming = request.getHeader(HEADER_NAME);
        // 不合法的原始值直接丟棄，不寫入 log
        String requestId = incoming != null && VALID_ID.matcher(incoming).matches()
                ? incoming
                : UUID.randomUUID().toString();
        request.setAttribute(ATTRIBUTE_NAME, requestId);
        return requestId;
    }
}

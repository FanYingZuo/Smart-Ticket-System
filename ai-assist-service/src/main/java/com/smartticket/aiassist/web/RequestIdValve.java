package com.smartticket.aiassist.web;

import jakarta.servlet.ServletException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.slf4j.MDC;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/** 為每個請求決定 request id（architecture.md 4.2），行為與 ticket-service 相同。 */
public class RequestIdValve extends ValveBase {

    public static final String HEADER_NAME = "X-Request-Id";
    public static final String MDC_KEY = "requestId";

    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    public RequestIdValve() {
        super(true);
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        String incoming = request.getHeader(HEADER_NAME);
        // error dispatch 沿用第一次決定的 id；不合法的原始值直接丟棄
        String requestId = request.getAttribute(MDC_KEY) instanceof String existing ? existing
                : incoming != null && VALID_ID.matcher(incoming).matches() ? incoming
                : UUID.randomUUID().toString();
        request.setAttribute(MDC_KEY, requestId);
        response.setHeader(HEADER_NAME, requestId);
        MDC.put(MDC_KEY, requestId);
        try {
            getNext().invoke(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }
}

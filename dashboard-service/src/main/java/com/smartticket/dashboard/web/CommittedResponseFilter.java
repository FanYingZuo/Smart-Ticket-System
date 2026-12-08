package com.smartticket.dashboard.web;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * 例外穿出時若回應已送出，記下當時的狀態供 {@link ErrorLogValve} 判斷是否加註。
 * 必須在例外離開 filter 鏈的當下取得：之後 Tomcat 會把狀態改為 500，與用戶端收到的不一定相同。
 * 不攔截例外，也不更動回應。
 */
public class CommittedResponseFilter implements Filter {

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        boolean completed = false;
        try {
            chain.doFilter(request, response);
            completed = true;
        } finally {
            if (!completed && response.isCommitted() && response instanceof HttpServletResponse http) {
                request.setAttribute(ErrorLogAttributes.COMMITTED_STATUS, http.getStatus());
            }
        }
    }
}

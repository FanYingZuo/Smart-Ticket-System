package com.smartticket.ticket.controller;

import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.security.JwtTicketCaller;
import com.smartticket.ticket.service.TicketCreationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 建單 API 的權限在解析請求內容之前檢查：帶多個業務角色的呼叫者即使送出不合法的內容也只收到 403。
 * 只作用於 {@link TicketController#create}；同一個 Controller 的狀態轉移等端點的檢查順序不受影響。
 * 權限規則本身仍在 Service（{@link TicketCreationService#requireCreatePermission}）。
 */
class TicketCreateAccessInterceptor implements HandlerInterceptor {

    static final String CREATE_METHOD_NAME = "create";

    private final TicketCreationService creationService;

    TicketCreateAccessInterceptor(TicketCreationService creationService) {
        this.creationService = creationService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod method
                && method.getBeanType() == TicketController.class
                && CREATE_METHOD_NAME.equals(method.getMethod().getName())) {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication == null || !(authentication.getPrincipal() instanceof Jwt jwt)) {
                // 過濾鏈已要求通過驗證，走到這裡代表設定錯誤，一律拒絕
                throw new BusinessException(ErrorCode.FORBIDDEN, "沒有權限執行此操作");
            }
            creationService.requireCreatePermission(JwtTicketCaller.from(jwt));
        }
        return true;
    }
}

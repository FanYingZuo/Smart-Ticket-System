package com.smartticket.dashboard.controller;

import com.smartticket.dashboard.exception.BusinessException;
import com.smartticket.dashboard.exception.ErrorCode;
import com.smartticket.dashboard.security.DashboardCaller;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 統計 API 的權限在解析查詢參數之前檢查：非管理者即使送出不合法的參數，也只收到 403。
 * 依處理請求的 Controller 判斷，不比對路徑。權限規則本身在 {@link DashboardCaller#requireAdmin()}。
 */
class DashboardAccessInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod method && method.getBeanType() == DashboardController.class) {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication == null || !(authentication.getPrincipal() instanceof Jwt jwt)) {
                // 過濾鏈已要求通過驗證，走到這裡代表設定錯誤，一律拒絕
                throw new BusinessException(ErrorCode.FORBIDDEN, "沒有權限執行此操作");
            }
            DashboardCaller.from(jwt).requireAdmin();
        }
        return true;
    }
}

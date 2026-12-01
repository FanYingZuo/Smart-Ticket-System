package com.smartticket.ticket.controller;

import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.security.JwtTicketCaller;
import com.smartticket.ticket.service.WorkClosureService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 臨時停班 API 的權限在解析請求內容之前檢查：沒有權限的呼叫者即使送出不合法的內容、參數或不存在的 ID，
 * 也只收到 403。{@code @Valid} 驗證與參數轉型早於 Controller 方法執行，只靠 Service 檢查做不到這個順序。
 * 權限規則本身仍在 Service（{@link WorkClosureService#requireManagementPermission}）。
 * 依處理請求的 Controller 判斷而非比對路徑；狀態轉移等其他 API 的檢查順序不受影響。
 */
class WorkClosureAccessInterceptor implements HandlerInterceptor {

    private final WorkClosureService workClosureService;

    WorkClosureAccessInterceptor(WorkClosureService workClosureService) {
        this.workClosureService = workClosureService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod method && method.getBeanType() == WorkClosureController.class) {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication == null || !(authentication.getPrincipal() instanceof Jwt jwt)) {
                // 過濾鏈已要求通過驗證，走到這裡代表設定錯誤，一律拒絕
                throw new BusinessException(ErrorCode.FORBIDDEN, "沒有權限執行此操作");
            }
            workClosureService.requireManagementPermission(JwtTicketCaller.from(jwt));
        }
        return true;
    }
}

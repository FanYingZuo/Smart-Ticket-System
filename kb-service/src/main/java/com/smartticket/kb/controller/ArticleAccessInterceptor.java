package com.smartticket.kb.controller;

import com.smartticket.kb.exception.BusinessException;
import com.smartticket.kb.exception.ErrorCode;
import com.smartticket.kb.security.JwtArticleCaller;
import com.smartticket.kb.service.ArticleService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 文章 API 的權限在解析請求內容之前檢查：沒有權限的呼叫者即使送出不合法的內容、參數或不存在的 ID，
 * 也只收到 403。{@code @Valid} 驗證與參數轉型早於 Controller 方法執行，只靠 Service 檢查做不到這個順序。
 * 權限規則本身仍在 Service（{@link ArticleService#requirePermission}）。
 */
class ArticleAccessInterceptor implements HandlerInterceptor {

    private final ArticleService articleService;

    ArticleAccessInterceptor(ArticleService articleService) {
        this.articleService = articleService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod method && method.getBeanType() == ArticleController.class) {
            RequiresArticlePermission required = method.getMethodAnnotation(RequiresArticlePermission.class);
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (required == null || authentication == null
                    || !(authentication.getPrincipal() instanceof Jwt jwt)) {
                // 過濾鏈已要求通過驗證、端點都應標示權限，走到這裡代表設定錯誤，一律拒絕
                throw new BusinessException(ErrorCode.FORBIDDEN, "沒有權限執行此操作");
            }
            articleService.requirePermission(required.value(), JwtArticleCaller.from(jwt));
        }
        return true;
    }
}

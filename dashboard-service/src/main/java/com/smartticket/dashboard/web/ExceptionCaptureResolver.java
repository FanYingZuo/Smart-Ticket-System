package com.smartticket.dashboard.web;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/**
 * 排在最前面記下 MVC 處理中的例外供 {@link ErrorLogValve} 使用。
 * 一律回傳 null，不處理例外，因此不影響回應的狀態碼與內容。
 *
 * <p>error dispatch 期間不記：此時的例外是產生錯誤回應時的次要錯誤（例如用戶端只接受 XML，
 * /error 丟出 406 例外），記下會蓋掉原始例外，或讓沒有例外的原始錯誤（例如 filter 回 401）被記成次要錯誤的原因。
 */
public class ExceptionCaptureResolver implements HandlerExceptionResolver, Ordered {

    @Override
    public ModelAndView resolveException(
            HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (request.getDispatcherType() != DispatcherType.ERROR) {
            request.setAttribute(ErrorLogAttributes.EXCEPTION, ex);
        }
        return null;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}

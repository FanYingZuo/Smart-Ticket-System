package com.smartticket.dashboard.web;

import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.validation.BindException;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.ArrayList;
import java.util.List;

/**
 * 錯誤紀錄的原因文字（architecture.md 4.2）。一律使用本系統自己定義的訊息，
 * 不寫框架例外原文、sendError 的訊息或使用者填的值。
 */
public final class ErrorReasons {

    private ErrorReasons() {
    }

    /**
     * 欄位驗證失敗的說明：欄位名稱與違反的規則。
     *
     * @param includeMessages 是否附上驗證訊息；只有訊息由本系統的 DTO 定義時才可為 true。
     *                        型別轉換失敗的訊息是框架原文（含輸入值），一律不附
     */
    public static String invalidFields(BindingResult result, boolean includeMessages) {
        List<String> items = new ArrayList<>();
        for (ObjectError error : result.getAllErrors()) {
            String name = error instanceof FieldError field ? fieldName(field.getField()) : error.getObjectName();
            String item = name + " 違反 " + error.getCode();
            boolean bindingFailure = error instanceof FieldError field && field.isBindingFailure();
            if (includeMessages && !bindingFailure) {
                item += "（" + error.getDefaultMessage() + "）";
            }
            items.add(item);
        }
        return String.join("、", items);
    }

    /** 方括號內的索引或 Map key 可能來自輸入，一律遮掉（從第一個 [ 到最後一個 ]）。 */
    static String fieldName(String field) {
        int open = field.indexOf('[');
        if (open < 0) {
            return field;
        }
        int close = field.lastIndexOf(']');
        return field.substring(0, open) + "[*]" + (close > open ? field.substring(close + 1) : "");
    }

    /** 依框架例外類型給出原因；無法辨識時依 HTTP 狀態。 */
    static String of(Throwable thrown, int status) {
        if (thrown instanceof BindException ex) {
            return "欄位驗證失敗：" + invalidFields(ex.getBindingResult(), false);
        }
        if (thrown instanceof HandlerMethodValidationException ex) {
            return "參數驗證失敗：" + invalidParameters(ex);
        }
        if (thrown instanceof MethodArgumentTypeMismatchException ex) {
            return "參數 " + ex.getName() + " 格式不正確";
        }
        if (thrown instanceof MissingServletRequestParameterException ex) {
            return "缺少必填參數 " + ex.getParameterName();
        }
        if (thrown instanceof MissingRequestHeaderException ex) {
            return "缺少必填 header " + ex.getHeaderName();
        }
        if (thrown instanceof HttpMessageNotReadableException) {
            return "請求內容缺漏或無法解析";
        }
        if (thrown instanceof NoResourceFoundException || thrown instanceof NoHandlerFoundException) {
            return "路徑不存在";
        }
        if (thrown instanceof HttpRequestMethodNotSupportedException) {
            return "此路徑不支援該請求方法";
        }
        if (thrown instanceof HttpMediaTypeNotSupportedException) {
            return "不支援的 Content-Type";
        }
        if (thrown instanceof HttpMediaTypeNotAcceptableException) {
            return "無法提供要求的回應格式";
        }
        // Token 本身無效是 401；這個例外代表驗證程序無法執行，例如連不到 Keycloak 取得金鑰
        if (thrown instanceof AuthenticationServiceException) {
            return "無法驗證 Token：身分驗證服務異常（例如無法取得驗證金鑰）";
        }
        return ofStatus(status);
    }

    private static String invalidParameters(HandlerMethodValidationException ex) {
        List<String> items = new ArrayList<>();
        ex.getAllValidationResults().forEach(result -> {
            String parameter = result.getMethodParameter().getParameterName();
            String name = parameter != null ? parameter : "#" + result.getMethodParameter().getParameterIndex();
            for (MessageSourceResolvable error : result.getResolvableErrors()) {
                String[] codes = error.getCodes();
                String rule = codes == null || codes.length == 0 ? "驗證規則" : codes[codes.length - 1];
                String target = error instanceof FieldError field
                        ? name + "." + fieldName(field.getField()) : name;
                items.add(target + " 違反 " + rule);
            }
        });
        return String.join("、", items);
    }

    private static String ofStatus(int status) {
        return switch (status) {
            case 400 -> "請求不合法";
            case 401 -> "未通過身分驗證";
            case 403 -> "權限不足";
            case 404 -> "找不到請求的資源";
            case 405 -> "此路徑不支援該請求方法";
            case 406 -> "無法提供要求的回應格式";
            case 413 -> "請求內容過大";
            case 415 -> "不支援的 Content-Type";
            case 503 -> "服務暫時無法使用";
            default -> status >= 500 ? "伺服器內部錯誤" : "請求被拒絕";
        };
    }
}

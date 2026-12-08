package com.smartticket.aiassist.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 將例外轉為 9.3 的錯誤格式。這裡不寫 log，只交代錯誤碼與原因，
 * 由 {@link ErrorLogValve} 統一寫一行（architecture.md 4.2）。
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorResponse> handleApi(ApiException ex, HttpServletRequest request) {
        return respond(request, ex.status(), ex.code(), ex.getMessage(), null, ex.logReason());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> handleInvalidBody(MethodArgumentNotValidException ex, HttpServletRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors().forEach(error ->
                fieldErrors.put(error.getField(), String.valueOf(error.getDefaultMessage())));
        // 驗證訊息由本系統的 DTO 定義，可寫入 log；使用者填的值不寫
        return respond(request, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "請求內容驗證失敗", fieldErrors,
                "請求內容驗證失敗：" + ErrorReasons.invalidFields(ex.getBindingResult(), true));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handleUnreadableBody(HttpServletRequest request) {
        String message = "請求內容缺漏或不是合法的 JSON";
        return respond(request, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message, null, message);
    }

    /** @param logReason 錯誤紀錄的原因，只能是本系統定義的訊息，不含使用者輸入值 */
    private static ResponseEntity<ErrorResponse> respond(HttpServletRequest request, HttpStatus status,
            String code, String message, Map<String, String> fieldErrors, String logReason) {
        ErrorLogAttributes.describe(request, status.value(), code, logReason);
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorResponse(code, message, fieldErrors));
    }
}

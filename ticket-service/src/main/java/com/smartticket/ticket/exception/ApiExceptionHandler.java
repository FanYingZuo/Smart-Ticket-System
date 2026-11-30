package com.smartticket.ticket.exception;

import com.smartticket.ticket.dto.ErrorResponse;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 將例外轉為 architecture.md 9.3 的錯誤格式。
 * 只處理明確列出的例外，其餘維持 Spring 預設行為；回應不夾帶框架例外原文，避免洩漏內部細節。
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    ResponseEntity<ErrorResponse> handleBusiness(BusinessException ex) {
        return respond(ex.getErrorCode(), ex.getMessage(), null);
    }

    /**
     * 併發衝突：樂觀鎖版本不符，或資料庫以鎖衝突、deadlock、鎖等待逾時呈現（architecture.md 9.3）。
     * 例外穿出 Service 交易時本次寫入已回滾；不自動重試。
     * 只列這兩類，不可放寬到 DataAccessException，否則約束違反等錯誤也會變成 409。
     */
    @ExceptionHandler({OptimisticLockingFailureException.class, PessimisticLockingFailureException.class})
    ResponseEntity<ErrorResponse> handleConcurrentModification() {
        return respond(ErrorCode.CONCURRENT_MODIFICATION,
                "工單同時被其他操作更新，本次轉移未寫入，請重新讀取工單後再試", null);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> handleInvalidBody(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.merge(error.getField(), String.valueOf(error.getDefaultMessage()),
                    (first, next) -> first + "；" + next);
        }
        return respond(ErrorCode.VALIDATION_FAILED, "請求內容驗證失敗", fieldErrors);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handleUnreadableBody(HttpMessageNotReadableException ex) {
        return respond(ErrorCode.VALIDATION_FAILED, "請求內容缺漏或不是合法的 JSON", null);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return respond(ErrorCode.VALIDATION_FAILED, "請求內容驗證失敗",
                Map.of(ex.getName(), "格式不正確"));
    }

    private static ResponseEntity<ErrorResponse> respond(
            ErrorCode code, String message, Map<String, String> fieldErrors) {
        return ResponseEntity.status(code.httpStatus())
                .body(new ErrorResponse(code.name(), message, fieldErrors));
    }
}

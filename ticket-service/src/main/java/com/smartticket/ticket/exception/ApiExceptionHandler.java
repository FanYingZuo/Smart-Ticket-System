package com.smartticket.ticket.exception;

import com.smartticket.ticket.dto.ErrorResponse;
import com.smartticket.ticket.web.ErrorLogAttributes;
import com.smartticket.ticket.web.ErrorReasons;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 將例外轉為 architecture.md 9.3 的錯誤格式。
 * 只處理明確列出的例外，其餘維持 Spring 預設行為；回應不夾帶框架例外原文，避免洩漏內部細節。
 * 這裡不寫 log，只交代錯誤碼與原因，由 {@code ErrorLogValve} 統一寫一行（architecture.md 4.2）。
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    ResponseEntity<ErrorResponse> handleBusiness(BusinessException ex, HttpServletRequest request) {
        String logReason = ex.getMessage();
        if (!ex.getFieldErrors().isEmpty()) {
            logReason += "：" + ex.getFieldErrors().entrySet().stream()
                    .map(entry -> entry.getKey() + " " + entry.getValue())
                    .collect(Collectors.joining("、"));
        }
        return respond(request, ex.getErrorCode(), ex.getMessage(), ex.getFieldErrors(), logReason);
    }

    /**
     * 併發衝突：樂觀鎖版本不符，或資料庫以鎖衝突、deadlock、鎖等待逾時呈現（architecture.md 9.3）。
     * 例外穿出 Service 交易時本次寫入已回滾；不自動重試。
     * 只列這兩類，不可放寬到 DataAccessException，否則約束違反等錯誤也會變成 409。
     */
    @ExceptionHandler({OptimisticLockingFailureException.class, PessimisticLockingFailureException.class})
    ResponseEntity<ErrorResponse> handleConcurrentModification(HttpServletRequest request) {
        String message = "工單同時被其他操作更新，本次操作未寫入，請重新讀取工單後再試";
        return respond(request, ErrorCode.CONCURRENT_MODIFICATION, message, null, message);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> handleInvalidBody(
            MethodArgumentNotValidException ex, HttpServletRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.merge(error.getField(), String.valueOf(error.getDefaultMessage()),
                    (first, next) -> first + "；" + next);
        }
        // 驗證訊息由本系統的 DTO 定義，可寫入 log；使用者填的值不寫
        return respond(request, ErrorCode.VALIDATION_FAILED, "請求內容驗證失敗", fieldErrors,
                "請求內容驗證失敗：" + ErrorReasons.invalidFields(ex.getBindingResult(), true));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handleUnreadableBody(HttpServletRequest request) {
        String message = "請求內容缺漏或不是合法的 JSON";
        return respond(request, ErrorCode.VALIDATION_FAILED, message, null, message);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorResponse> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        return respond(request, ErrorCode.VALIDATION_FAILED, "請求內容驗證失敗",
                Map.of(ex.getName(), "格式不正確"), "請求內容驗證失敗：" + ex.getName() + " 格式不正確");
    }

    /** @param logReason 錯誤紀錄的原因（architecture.md 4.2），只能是本系統定義的訊息，不含使用者輸入值 */
    private static ResponseEntity<ErrorResponse> respond(HttpServletRequest request,
            ErrorCode code, String message, Map<String, String> fieldErrors, String logReason) {
        ErrorLogAttributes.describe(request, code.httpStatus().value(), code.name(), logReason);
        // 固定回 JSON：若依 Accept 協商，用戶端只接受其他格式時本方法的回應寫不出去，會變成 500
        return ResponseEntity.status(code.httpStatus())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorResponse(code.name(), message, fieldErrors));
    }
}

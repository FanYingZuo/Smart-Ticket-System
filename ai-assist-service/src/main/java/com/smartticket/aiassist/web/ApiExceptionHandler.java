package com.smartticket.aiassist.web;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/** 將例外轉為 9.3 的錯誤格式並記一行 log；不寫使用者輸入值與框架例外原文（architecture.md 4.2）。 */
@Slf4j
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorResponse> handleApi(ApiException ex, HttpServletRequest request) {
        return respond(request, ex.status(), ex.code(), ex.getMessage(), null);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> handleInvalidBody(MethodArgumentNotValidException ex, HttpServletRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors().forEach(error ->
                fieldErrors.put(error.getField(), String.valueOf(error.getDefaultMessage())));
        return respond(request, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "請求內容驗證失敗", fieldErrors);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handleUnreadableBody(HttpServletRequest request) {
        return respond(request, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "請求內容缺漏或不是合法的 JSON", null);
    }

    private static ResponseEntity<ErrorResponse> respond(HttpServletRequest request, HttpStatus status,
            String code, String message, Map<String, String> fieldErrors) {
        String line = "{} {} -> {} {}：{}";
        Object[] args = {request.getMethod(), request.getRequestURI(), status.value(), code, message};
        if (status.is5xxServerError()) {
            log.error(line, args);
        } else {
            log.warn(line, args);
        }
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorResponse(code, message, fieldErrors));
    }
}

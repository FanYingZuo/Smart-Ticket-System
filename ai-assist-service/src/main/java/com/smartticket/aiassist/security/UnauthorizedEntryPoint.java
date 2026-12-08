package com.smartticket.aiassist.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.web.ErrorLogAttributes;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 未帶 Token 或 Token 無效時回 401（architecture.md 9.3）。
 * 回應與錯誤紀錄只用本系統自己定義的訊息：框架例外原文可能夾帶 Token 內容，兩者都不寫入。
 * 不使用框架預設的 entry point，因為它會把例外原文放進 {@code WWW-Authenticate} header。
 * 這裡不寫 log，由 {@code ErrorLogValve} 統一寫一行（architecture.md 4.2）。
 */
class UnauthorizedEntryPoint implements AuthenticationEntryPoint {

    private static final String CODE = "UNAUTHORIZED";
    private static final String MISSING_TOKEN = "未帶 Bearer Token";
    private static final String INVALID_TOKEN = "Token 無效";

    private final ObjectMapper objectMapper;

    UnauthorizedEntryPoint(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        boolean invalidToken = authException instanceof OAuth2AuthenticationException;
        String message = invalidToken ? INVALID_TOKEN : MISSING_TOKEN;
        ErrorLogAttributes.describe(request, HttpServletResponse.SC_UNAUTHORIZED, CODE, message);

        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE,
                invalidToken ? "Bearer error=\"invalid_token\"" : "Bearer");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        Map<String, String> body = new LinkedHashMap<>();
        body.put("code", CODE);
        body.put("message", message);
        objectMapper.writeValue(response.getOutputStream(), body);
    }
}

package com.smartticket.aiassist.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.aiassist.web.ErrorLogAttributes;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** 過濾鏈判定角色不符時回 403（architecture.md 4.1、9.3）；log 由 {@code ErrorLogValve} 統一寫一行（4.2）。 */
class ForbiddenHandler implements AccessDeniedHandler {

    private static final String CODE = "FORBIDDEN";
    private static final String MESSAGE = "沒有權限執行此操作";

    private final ObjectMapper objectMapper;

    ForbiddenHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException {
        ErrorLogAttributes.describe(request, HttpServletResponse.SC_FORBIDDEN, CODE, MESSAGE);

        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        Map<String, String> body = new LinkedHashMap<>();
        body.put("code", CODE);
        body.put("message", MESSAGE);
        objectMapper.writeValue(response.getOutputStream(), body);
    }
}

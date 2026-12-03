package com.smartticket.aiassist.web;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/** 錯誤回應格式（architecture.md 9.3）。 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record ErrorResponse(String code, String message, Map<String, String> fieldErrors) {
}

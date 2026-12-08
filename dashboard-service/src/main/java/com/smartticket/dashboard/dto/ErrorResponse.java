package com.smartticket.dashboard.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/** 錯誤回應（architecture.md 9.3）。fieldErrors 只在有欄位層級錯誤時出現，key 為欄位名稱。 */
public record ErrorResponse(
        String code,
        String message,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> fieldErrors) {
}

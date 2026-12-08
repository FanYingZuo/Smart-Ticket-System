package com.smartticket.dashboard.controller;

import com.smartticket.dashboard.dto.LocalDateTimeText;
import com.smartticket.dashboard.exception.BusinessException;
import com.smartticket.dashboard.exception.ErrorCode;
import org.springframework.util.MultiValueMap;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 解析 SLA 查詢的 from、to（格式與 ticket-service 臨時停班查詢相同）。
 * 不合法的參數一次全部回報（400 VALIDATION_FAILED），訊息不含輸入值。同一參數重複出現視為不合法；未列出的參數忽略。
 */
record SlaQueryParameters(LocalDateTime from, LocalDateTime to) {

    static SlaQueryParameters parse(MultiValueMap<String, String> parameters) {
        Map<String, String> errors = new LinkedHashMap<>();
        LocalDateTime from = parseTime(parameters, "from", errors);
        LocalDateTime to = parseTime(parameters, "to", errors);
        // from 不早於 to 即不合法（to 不含）；只在兩者都合法時檢查，避免重複報錯
        if (errors.isEmpty() && from != null && to != null && !from.isBefore(to)) {
            errors.put("from", "須早於 to");
        }
        if (!errors.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "查詢參數驗證失敗", errors);
        }
        return new SlaQueryParameters(from, to);
    }

    /** 未提供或不合法時回傳 null；不合法時記錄錯誤。 */
    private static LocalDateTime parseTime(MultiValueMap<String, String> parameters, String name,
                                           Map<String, String> errors) {
        List<String> values = parameters.get(name);
        if (values == null || values.isEmpty()) {
            return null;
        }
        if (values.size() > 1) {
            errors.put(name, "只能提供一次");
            return null;
        }
        return LocalDateTimeText.parse(values.get(0)).orElseGet(() -> {
            errors.put(name, LocalDateTimeText.FORMAT_MESSAGE);
            return null;
        });
    }
}

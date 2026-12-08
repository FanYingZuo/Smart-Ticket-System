package com.smartticket.dashboard.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;

/**
 * 單一優先級（或整體）的 SLA 統計（architecture.md 9.5）。
 * 比率為 0～1，四捨五入到小數 4 位；分母為 0 時為 null。
 * priority 只在單一優先級時出現，整體統計不含此欄位。
 */
public record SlaStats(
        @JsonInclude(JsonInclude.Include.NON_NULL) String priority,
        long responseTotal,
        long responseMet,
        BigDecimal responseRate,
        long resolutionTotal,
        long resolutionMet,
        BigDecimal resolutionRate) {
}

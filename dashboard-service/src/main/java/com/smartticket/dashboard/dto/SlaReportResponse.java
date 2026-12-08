package com.smartticket.dashboard.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * SLA 達成率回應（architecture.md 9.5）。
 *
 * @param from       統計期間起點（含），未指定時為 null
 * @param to         統計期間終點（不含），未指定時為 null
 * @param priorities 依 P1、P2、P3 排列，即使沒有工單也會列出（數量為 0、比率為 null）
 * @param overall    整體統計，不含 priority
 */
public record SlaReportResponse(
        LocalDateTime from,
        LocalDateTime to,
        List<SlaStats> priorities,
        SlaStats overall) {
}

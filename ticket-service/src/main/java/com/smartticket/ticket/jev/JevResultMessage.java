package com.smartticket.ticket.jev;

import java.math.BigDecimal;

/**
 * 已通過型別檢查的「Jev 判斷結果」訊息（architecture.md 5.2）。
 * 判斷失敗或缺漏的項目為 null，表示未判斷，不等於否（6.3）。
 * 分數為訊息中的原值，範圍檢查與四捨五入由 {@link JevResultService} 處理。
 *
 * @param eventId 事件唯一識別（UUID）
 */
public record JevResultMessage(
        String eventId,
        long ticketId,
        Boolean needsEscalation,
        Boolean securityIncident,
        BigDecimal difficultyScore,
        BigDecimal urgencyScore,
        BigDecimal impactScore) {
}

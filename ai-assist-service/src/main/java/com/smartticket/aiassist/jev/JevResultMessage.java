package com.smartticket.aiassist.jev;

import java.math.BigDecimal;

/**
 * 「Jev 判斷結果」訊息（architecture.md 5.2）。JSON 欄位名稱即 record 元件名稱（camelCase）。
 * 判斷失敗的項目為 null。分數為 1.00～5.00（Jev 原值 0～4 加 1，2026-12-10 定案）。
 *
 * @param eventId 本則訊息的事件 id（新的 UUID），同時設為 AMQP messageId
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

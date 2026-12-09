package com.smartticket.aiassist.jev;

import java.math.BigDecimal;

/**
 * 一張工單的 Jev 判斷結果（architecture.md 5.2、5.3）。判斷失敗的項目為 null，表示未判斷，不等於否（6.3）。
 *
 * @param needsEscalation  noul ≥ 門檻為 true，< 門檻為 false，失敗為 null
 * @param securityIncident 同上
 * @param difficultyScore  1.00～5.00，失敗為 null
 * @param urgencyScore     同上
 * @param impactScore      同上
 */
public record JevAssessment(
        Boolean needsEscalation,
        Boolean securityIncident,
        BigDecimal difficultyScore,
        BigDecimal urgencyScore,
        BigDecimal impactScore) {
}

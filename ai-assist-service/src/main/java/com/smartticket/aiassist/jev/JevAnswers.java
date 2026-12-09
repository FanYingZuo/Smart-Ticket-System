package com.smartticket.aiassist.jev;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * 解析後的 Jev 回應（已通過型別與範圍檢查）。{@code values} 只含通過檢查的題目；
 * {@code failures} 列出失敗的題目與類型。兩者不重疊，未出現在 values 的題目即為 null（未判斷，不等於否）。
 *
 * @param values   noul 為原值（0～1），score 為 HALF_UP 後兩位小數（1～5）
 * @param failures 失敗的題目與類型
 */
public record JevAnswers(Map<JevQuestion, BigDecimal> values, Map<JevQuestion, JevFailureType> failures) {

    public JevAnswers {
        // 不用 new EnumMap<>(map)：來源為空的非 EnumMap 時會丟例外
        Map<JevQuestion, BigDecimal> valueCopy = new EnumMap<>(JevQuestion.class);
        valueCopy.putAll(values);
        Map<JevQuestion, JevFailureType> failureCopy = new EnumMap<>(JevQuestion.class);
        failureCopy.putAll(failures);
        values = Collections.unmodifiableMap(valueCopy);
        failures = Collections.unmodifiableMap(failureCopy);
    }

    /** 整批失敗（未設定金鑰、呼叫失敗、回應無法解析）：五題都是同一種失敗。 */
    public static JevAnswers allFailed(JevFailureType type) {
        Map<JevQuestion, JevFailureType> failures = new EnumMap<>(JevQuestion.class);
        for (JevQuestion question : JevQuestion.values()) {
            failures.put(question, type);
        }
        return new JevAnswers(Map.of(), failures);
    }

    /** 題目的數值；失敗或缺漏時為 null。 */
    public BigDecimal value(JevQuestion question) {
        return values.get(question);
    }
}

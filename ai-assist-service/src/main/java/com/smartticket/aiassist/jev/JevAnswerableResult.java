package com.smartticket.aiassist.jev;

import java.math.BigDecimal;

/**
 * 問答把關題目 {@code answerable} 的解析結果：成功時有機率（0～1，原值）、{@code failure} 為 null；
 * 失敗時只有失敗類型。兩者恰有一個不為 null。
 *
 * @param probability 通過型別與範圍檢查的 noul 機率
 * @param failure     失敗類型
 */
public record JevAnswerableResult(BigDecimal probability, JevFailureType failure) {

    public static JevAnswerableResult ok(BigDecimal probability) {
        return new JevAnswerableResult(probability, null);
    }

    public static JevAnswerableResult failed(JevFailureType failure) {
        return new JevAnswerableResult(null, failure);
    }
}

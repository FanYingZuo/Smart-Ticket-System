package com.smartticket.aiassist.jev;

import java.util.List;
import java.util.Locale;

/**
 * Jev 的五個題目（architecture.md 5.2、5.3）。兩個例外標記（noul）與三個分數（score）放在同一個請求。
 * 題目名稱與說明依 architecture.md 5.2「Request 結構」（2026-12-10 以真實呼叫確認格式）。
 * <p>
 * 分數題的 instructions 只寫題目主題；5.3 的五級定義放在 {@code criteria} 陣列。
 * {@code score} 題缺少 {@code criteria} 時，Jev 對整個請求回 422。
 */
public enum JevQuestion {

    NEEDS_ESCALATION("needs_escalation", JevValueType.NOUL, "是否需要主管立即介入"),
    SECURITY_INCIDENT("security_incident", JevValueType.NOUL, "是否疑似資安事件（帳號遭盜用、釣魚、惡意程式等）"),
    DIFFICULTY("difficulty", JevValueType.SCORE, "處理難度",
            "照標準步驟即可完成",
            "需要簡單排查",
            "需要分析多個可能原因",
            "需要跨系統或跨組合作",
            "原因不明或需要外部廠商支援"),
    URGENCY("urgency", JevValueType.SCORE, "緊急程度",
            "可以之後再處理",
            "稍有不便，工作可繼續",
            "部分工作受阻",
            "重要工作受阻，替代方法有限",
            "工作完全停擺，不能等"),
    IMPACT("impact", JevValueType.SCORE, "影響範圍",
            "只影響一人，有替代方法",
            "一人的工作受阻",
            "一個小組受影響",
            "一個部門受影響",
            "多個部門或全公司受影響");

    /** 題型：noul 為 0～1 的機率；score 為 Jev 由 0 起算的分數（五級為 0～4）。 */
    public enum JevValueType {
        NOUL, SCORE;

        /** 題型名稱，同時是請求的 type，以及回應中放數值的欄位名稱。 */
        public String wireName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final String wireName;
    private final JevValueType valueType;
    private final String instructions;
    private final List<String> criteria;

    JevQuestion(String wireName, JevValueType valueType, String instructions, String... criteria) {
        this.wireName = wireName;
        this.valueType = valueType;
        this.instructions = instructions;
        this.criteria = List.of(criteria);
    }

    /** 題目代碼，例如 needs_escalation。 */
    public String wireName() {
        return wireName;
    }

    public JevValueType valueType() {
        return valueType;
    }

    public String instructions() {
        return instructions;
    }

    /** score 題的各級說明，依序對應 architecture.md 5.3 表格的 1～5 分；noul 題為空清單。 */
    public List<String> criteria() {
        return criteria;
    }
}

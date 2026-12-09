package com.smartticket.aiassist.jev;

/**
 * 降級事件的失敗類型（architecture.md 5.2）。只作為 log 的類型名稱，不含 Jev 回傳原文。
 */
public enum JevFailureType {
    /** 未設定 JEV_API_KEY，未呼叫 Jev */
    NOT_CONFIGURED,
    /** 呼叫逾時（(b) 為 ai.jev.timeout；問答把關為 ai.jev.ask-timeout） */
    TIMEOUT,
    /** Jev 回傳非 2xx 狀態碼 */
    UPSTREAM_ERROR,
    /** 連線失敗或其他呼叫錯誤 */
    CALL_ERROR,
    /** 回應不是合法的 JSON 物件 */
    INVALID_RESPONSE,
    /** 題目缺漏或為 null */
    MISSING,
    /** 題型不符（例如 noul 給了字串） */
    TYPE_MISMATCH,
    /** 數值超出範圍（noul 不在 0～1，score 的 Jev 原值不在 0～4） */
    OUT_OF_RANGE
}

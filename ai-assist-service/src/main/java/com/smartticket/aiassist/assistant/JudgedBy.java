package com.smartticket.aiassist.assistant;

/** 判斷是否足以回答的依據（architecture.md 5.1）。 */
public enum JudgedBy {
    /** Jev 判斷（Jev (c) 上線後才會使用） */
    JEV,
    /** 相關度門檻判斷 */
    THRESHOLD,
    /** kb-service 沒有回傳任何結果 */
    NO_RESULTS,
    /** 呼叫端指定 useRag=false，未檢索 */
    DISABLED
}

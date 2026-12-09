package com.smartticket.aiassist.assistant;

/** 判斷是否足以回答的依據（architecture.md 5.1、5.4）。 */
public enum JudgedBy {
    /** Jev 判斷全部檢索結果是否足以回答（可回答或不可回答皆是；architecture.md 5.4） */
    JEV,
    /** Jev 未設定、逾時或失敗，退回相關度門檻判斷（ai.rag.similarity-threshold，並記降級事件） */
    THRESHOLD,
    /** kb-service 沒有回傳任何結果，未呼叫 Jev 與模型 */
    NO_RESULTS,
    /** 呼叫端指定 useRag=false，未檢索，也未呼叫 Jev */
    DISABLED
}

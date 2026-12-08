package com.smartticket.aiassist.assistant;

import java.util.List;

/**
 * RAG 問答回應（architecture.md 5.1）。
 *
 * @param answered 是否產生回答；沒有足夠內容時為 false，answer 為設定的固定文字
 * @param answer   回答文字
 * @param sources  來源，一律取自交給模型的檢索結果，依 score 由高到低，同一來源只列一次
 * @param judgedBy 判斷依據
 */
public record AskReply(boolean answered, String answer, List<Source> sources, JudgedBy judgedBy) {

    /** 來源引用。sourceId 取自 kb-service 的檢索結果。 */
    public record Source(String sourceType, long sourceId, String title, double score) {
    }
}

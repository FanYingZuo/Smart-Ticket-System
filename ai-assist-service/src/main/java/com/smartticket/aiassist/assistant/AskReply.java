package com.smartticket.aiassist.assistant;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * RAG 問答回應（architecture.md 5.1、5.4）。
 *
 * @param answered 是否產生回答；沒有足夠內容時為 false，answer 為設定的固定文字
 * @param answer   回答文字
 * @param sources  來源，一律取自交給模型的檢索結果，依 score 由高到低，同一來源只列一次
 * @param judgedBy 判斷依據：JEV 為 Jev 判斷全部檢索結果（可回答時交給模型與列為來源的就是這一組，不再套相關度門檻）；
 *                 THRESHOLD 為 Jev 未設定、逾時或失敗而退回相關度門檻；NO_RESULTS 為沒有檢索結果；DISABLED 為未檢索
 */
public record AskReply(
        boolean answered,
        String answer,
        List<Source> sources,
        @Schema(description = "判斷是否足以回答的依據。JEV：由 Jev 判斷全部檢索結果（可回答時，交給模型與列為來源的是同一組，"
                + "不再套相關度門檻）；THRESHOLD：Jev 未設定、逾時或失敗，退回相關度門檻；"
                + "NO_RESULTS：沒有任何檢索結果；DISABLED：useRag=false，未檢索")
        JudgedBy judgedBy) {

    /** 來源引用。sourceId 取自 kb-service 的檢索結果。 */
    public record Source(String sourceType, long sourceId, String title, double score) {
    }
}

package com.smartticket.aiassist.jev;

/**
 * 問答把關時送給 Jev 判斷的一筆檢索結果（architecture.md 5.4：文章 id、標題、內容片段）。
 * 由問答流程從 kb-service 的檢索結果轉成，讓 jev 套件不依賴 assistant 套件。
 * 內容在這裡保持完整；送給 Jev 前的字數上限由 {@link JevConverter} 處理。
 *
 * @param sourceType {@code ARTICLE} 或 {@code TICKET}
 * @param sourceId   文章 id 或工單 id
 * @param title      標題，可為 null（送出時視為空字串）
 * @param content    命中的段落文字，可為 null（送出時視為空字串）
 */
public record JevEvidence(String sourceType, long sourceId, String title, String content) {
}

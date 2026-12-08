package com.smartticket.kb.rag;

/**
 * 搜尋結果的一筆（architecture.md 9.2）。
 *
 * @param content 命中的段落文字
 * @param score 1 − cosine distance，越大越相關
 */
public record KbSearchResult(String sourceType, long sourceId, String title, String content, double score) {
}

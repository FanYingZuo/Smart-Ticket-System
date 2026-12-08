package com.smartticket.aiassist.assistant;

/** kb-service 搜尋結果的一筆（architecture.md 9.2）。 */
public record SearchHit(String sourceType, long sourceId, String title, String content, double score) {
}

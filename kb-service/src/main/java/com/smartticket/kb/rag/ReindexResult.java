package com.smartticket.kb.rag;

/** 補索引的結果（architecture.md 5.1、9.2），即 POST /api/kb/reindex 的回應。 */
public record ReindexResult(int indexedArticles, int failedArticles) {
}

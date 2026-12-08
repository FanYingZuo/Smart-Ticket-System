package com.smartticket.kb.service;

import com.smartticket.kb.entity.Article;

/**
 * 文章異動的事件（architecture.md 5.1「同步時機」）。在文章的資料庫交易內發布，
 * 由 rag 套件的監聽器於交易提交後同步索引。內容為交易內的快照，不再回頭讀資料庫。
 *
 * @param title 刪除時為 null
 * @param content 刪除時為 null
 * @param category 刪除時為 null；沒有分類時為 null
 */
public record ArticleIndexEvent(Operation operation, Long articleId, String title, String content, String category) {

    public enum Operation {
        CREATE,
        UPDATE,
        DELETE
    }

    static ArticleIndexEvent of(Operation operation, Article article) {
        return new ArticleIndexEvent(operation, article.getId(), article.getTitle(), article.getContent(),
                article.getCategory());
    }

    public static ArticleIndexEvent deleted(Long articleId) {
        return new ArticleIndexEvent(Operation.DELETE, articleId, null, null, null);
    }
}

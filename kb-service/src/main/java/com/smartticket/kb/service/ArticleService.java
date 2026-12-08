package com.smartticket.kb.service;

import com.smartticket.kb.entity.Article;
import com.smartticket.kb.exception.BusinessException;
import com.smartticket.kb.exception.ErrorCode;
import com.smartticket.kb.repository.ArticleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 知識庫文章的新增、查詢、更新與刪除（architecture.md 4.1、9.2）。每個操作都在查詢資料之前檢查權限。
 * 新增、更新、刪除會在交易內發布 {@link ArticleIndexEvent}，索引於交易提交後同步（architecture.md 5.1）。
 */
@Service
@RequiredArgsConstructor
public class ArticleService {

    private final ArticleRepository articleRepository;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * 文章操作的權限。各操作都會自行檢查；另開放給 API 層在解析請求內容之前呼叫，
     * 讓沒有權限的呼叫者一律只收到 403。
     *
     * @throws BusinessException FORBIDDEN
     */
    public void requirePermission(ArticleAction action, ArticleCaller caller) {
        switch (action) {
            case READ -> caller.requireReader();
            case WRITE -> caller.requireEditor();
            case DELETE, REINDEX -> caller.requireAdmin();
        }
    }

    /** 欄位的必填與長度由呼叫端驗證（更新亦同）。 */
    @Transactional
    public Article create(String title, String content, String category, ArticleCaller caller) {
        requirePermission(ArticleAction.WRITE, caller);
        Article article = new Article();
        apply(article, title, content, category);
        Article saved = articleRepository.save(article);
        eventPublisher.publishEvent(ArticleIndexEvent.of(ArticleIndexEvent.Operation.CREATE, saved));
        return saved;
    }

    /** @param category 只列出此分類的文章；null 表示不限 */
    @Transactional(readOnly = true)
    public Page<Article> search(String category, Pageable pageable, ArticleCaller caller) {
        requirePermission(ArticleAction.READ, caller);
        return category == null
                ? articleRepository.findAll(pageable)
                : articleRepository.findByCategory(category, pageable);
    }

    @Transactional(readOnly = true)
    public Article get(Long id, ArticleCaller caller) {
        requirePermission(ArticleAction.READ, caller);
        return find(id);
    }

    /** 整筆取代：未提供的 category 會清空。內容與現有資料完全相同時不算異動，updatedAt 不變。 */
    @Transactional
    public Article update(Long id, String title, String content, String category, ArticleCaller caller) {
        requirePermission(ArticleAction.WRITE, caller);
        Article article = find(id);
        apply(article, title, content, category);
        // 立即 flush 讓 @LastModifiedDate（Auditing）在組回應之前寫入，回應的 updatedAt 才是更新後的值
        Article saved = articleRepository.saveAndFlush(article);
        eventPublisher.publishEvent(ArticleIndexEvent.of(ArticleIndexEvent.Operation.UPDATE, saved));
        return saved;
    }

    @Transactional
    public void delete(Long id, ArticleCaller caller) {
        requirePermission(ArticleAction.DELETE, caller);
        Article article = find(id);
        articleRepository.delete(article);
        eventPublisher.publishEvent(ArticleIndexEvent.deleted(article.getId()));
    }

    private Article find(Long id) {
        return articleRepository.findById(id).orElseThrow(
                () -> new BusinessException(ErrorCode.ARTICLE_NOT_FOUND, "找不到知識庫文章 " + id));
    }

    private static void apply(Article article, String title, String content, String category) {
        article.setTitle(title);
        article.setContent(content);
        // 空白分類視同未分類
        article.setCategory(category == null || category.isBlank() ? null : category);
    }
}

package com.smartticket.kb.rag;

import com.smartticket.kb.entity.Article;
import com.smartticket.kb.repository.ArticleRepository;
import com.smartticket.kb.service.ArticleAction;
import com.smartticket.kb.service.ArticleCaller;
import com.smartticket.kb.service.ArticleIndexEvent;
import com.smartticket.kb.service.ArticleService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 文章向量的寫入、刪除與補建（architecture.md 5.1「RAG 索引與檢索」）。
 *
 * <p>失敗處理：文章異動時的同步失敗只記 ERROR（文章 id、操作、失敗類型；不記內容），不丟給文章 API。
 * 補建（reindex 與啟動補索引）共用同一把鎖，同一時間只執行一個。文章的即時同步不取這把鎖，
 * 因此補建進行中發生的文章異動，可能被補建時讀到的舊快照覆蓋；以再次補建修復。
 */
@Slf4j
@Service
public class KbIndexService {

    static final String SOURCE_TYPE_ARTICLE = "ARTICLE";
    /**
     * TokenTextSplitter 的參數（minChunkSizeChars、minChunkLengthToEmbed、maxNumChunks、keepSeparator）。
     * minChunkLengthToEmbed 由預設 5 改為 1，使短文章（少於 5 字）不會被靜默丟棄。
     */
    private static final int MIN_CHUNK_SIZE_CHARS = 350;
    private static final int MIN_CHUNK_LENGTH_TO_EMBED = 1;
    private static final int MAX_NUM_CHUNKS = 10000;
    private static final boolean KEEP_SEPARATOR = true;

    private final KbVectorStore vectorStore;
    private final ArticleRepository articleRepository;
    private final ArticleService articleService;
    private final TokenTextSplitter splitter;
    private final ReentrantLock rebuildLock = new ReentrantLock();

    public KbIndexService(KbVectorStore vectorStore, ArticleRepository articleRepository,
                          ArticleService articleService, KbProperties properties) {
        this.vectorStore = vectorStore;
        this.articleRepository = articleRepository;
        this.articleService = articleService;
        this.splitter = new TokenTextSplitter(properties.getIndex().getChunkSize(), MIN_CHUNK_SIZE_CHARS,
                MIN_CHUNK_LENGTH_TO_EMBED, MAX_NUM_CHUNKS, KEEP_SEPARATOR);
    }

    /**
     * 文章交易提交後的同步。任何失敗都只記 ERROR，不丟例外，文章 API 照常回成功。
     * 修改與刪除時先刪除該文章的全部向量；修改再寫入新段落。
     */
    public void sync(ArticleIndexEvent event) {
        Long articleId = event.articleId();
        String operation = event.operation().name();
        try {
            switch (event.operation()) {
                case CREATE -> addArticle(articleId, event.title(), event.content(), event.category());
                case UPDATE -> {
                    removeArticle(articleId);
                    addArticle(articleId, event.title(), event.content(), event.category());
                }
                case DELETE -> removeArticle(articleId);
            }
        } catch (EmbeddingException e) {
            logFailure(articleId, operation, "EMBEDDING");
        } catch (VectorStoreException e) {
            logFailure(articleId, operation, "CHROMA");
        } catch (RuntimeException e) {
            logFailure(articleId, operation, "UNKNOWN");
        }
    }

    /**
     * 補建 API（architecture.md 9.2）。只限 ADMIN。
     * 向量庫無法刪除既有向量時，整批視為失敗並回 200，failedArticles 為文章總數。
     */
    public ReindexResult reindex(ArticleCaller caller) {
        articleService.requirePermission(ArticleAction.REINDEX, caller);
        try {
            return rebuildAll();
        } catch (VectorStoreException e) {
            log.error("補索引失敗：無法刪除既有的文章向量，operation=REINDEX, type=CHROMA");
            return new ReindexResult(0, (int) articleRepository.count());
        }
    }

    /**
     * 刪除全部 ARTICLE 向量，再依資料庫重建。TICKET 向量不受影響。
     * 向量庫無法刪除時丟出 VectorStoreException；單篇文章失敗只計入 failedArticles。
     */
    public ReindexResult rebuildAll() {
        rebuildLock.lock();
        try {
            vectorStore.delete(sourceTypeFilter(SOURCE_TYPE_ARTICLE));
            int indexed = 0;
            int failed = 0;
            for (Article article : articleRepository.findAll()) {
                try {
                    addArticle(article.getId(), article.getTitle(), article.getContent(), article.getCategory());
                    indexed++;
                } catch (EmbeddingException e) {
                    failed++;
                    logFailure(article.getId(), "REINDEX", "EMBEDDING");
                } catch (VectorStoreException e) {
                    failed++;
                    logFailure(article.getId(), "REINDEX", "CHROMA");
                }
            }
            return new ReindexResult(indexed, failed);
        } finally {
            rebuildLock.unlock();
        }
    }

    /**
     * 啟動補索引：向量庫中沒有任何 ARTICLE 向量時重建一次，已有向量就不動。
     * 回傳是否執行了重建。向量庫未就緒時丟出 VectorStoreException，由呼叫端重試。
     */
    public boolean backfillIfEmpty() {
        rebuildLock.lock();
        try {
            if (vectorStore.hasDocuments(sourceTypeFilter(SOURCE_TYPE_ARTICLE))) {
                return false;
            }
            rebuildAll();
            return true;
        } finally {
            rebuildLock.unlock();
        }
    }

    private void addArticle(Long articleId, String title, String content, String category) {
        List<Document> chunks = splitter.apply(List.of(Document.builder().text(content).build()));
        List<Document> documents = new ArrayList<>();
        for (int chunkIndex = 0; chunkIndex < chunks.size(); chunkIndex++) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("sourceType", SOURCE_TYPE_ARTICLE);
            metadata.put("sourceId", articleId);
            metadata.put("title", title);
            // 沒有分類時省略，Spring AI 的 metadata 不接受 null
            if (category != null) {
                metadata.put("category", category);
            }
            metadata.put("chunkIndex", chunkIndex);
            documents.add(Document.builder()
                    .id(vectorId(articleId, chunkIndex))
                    .text(chunks.get(chunkIndex).getText())
                    .metadata(metadata)
                    .build());
        }
        vectorStore.add(documents);
    }

    private void removeArticle(Long articleId) {
        FilterExpressionBuilder builder = new FilterExpressionBuilder();
        vectorStore.delete(builder.and(
                builder.eq("sourceType", SOURCE_TYPE_ARTICLE),
                builder.eq("sourceId", articleId)).build());
    }

    private static Filter.Expression sourceTypeFilter(String sourceType) {
        return new FilterExpressionBuilder().eq("sourceType", sourceType).build();
    }

    /** 向量 id 格式：{sourceType}-{sourceId}-{chunkIndex}，例如 ARTICLE-12-0（architecture.md 5.1）。 */
    static String vectorId(Long articleId, int chunkIndex) {
        return SOURCE_TYPE_ARTICLE + "-" + articleId + "-" + chunkIndex;
    }

    /** 只記文章 id、操作與失敗類型，不記標題、內容或查詢文字。 */
    private static void logFailure(Long articleId, String operation, String type) {
        log.error("知識庫索引失敗：article={}, operation={}, type={}", articleId, operation, type);
    }
}

package com.smartticket.kb.rag;

import com.smartticket.kb.exception.BusinessException;
import com.smartticket.kb.exception.ErrorCode;
import com.smartticket.kb.repository.ArticleRepository;
import com.smartticket.kb.service.ArticleAction;
import com.smartticket.kb.service.ArticleCaller;
import com.smartticket.kb.service.ArticleService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 知識庫搜尋（architecture.md 5.1「搜尋 API」）。
 * Metadata Filtering 依呼叫者的角色在這裡決定，請求不能指定：EMPLOYEE 只搜文章；ENGINEER、ADMIN 搜文章與工單。
 * log 不記查詢文字與命中內容。
 */
@Slf4j
@Service
public class KbSearchService {

    static final int DEFAULT_TOP_K = 4;
    static final int MIN_TOP_K = 1;
    static final int MAX_TOP_K = 10;
    static final int MAX_QUERY_LENGTH = 1000;

    private static final String EMPLOYEE_ROLE = "EMPLOYEE";
    private static final String ARTICLE = "ARTICLE";
    private static final String TICKET = "TICKET";

    private final KbVectorStore vectorStore;
    private final ArticleService articleService;
    private final ArticleRepository articleRepository;

    public KbSearchService(KbVectorStore vectorStore, ArticleService articleService,
                           ArticleRepository articleRepository) {
        this.vectorStore = vectorStore;
        this.articleService = articleService;
        this.articleRepository = articleRepository;
    }

    /**
     * @param topK null 時用預設值 4
     * @throws BusinessException FORBIDDEN（沒有業務角色或多個業務角色）、VALIDATION_FAILED、KB_SEARCH_UNAVAILABLE
     */
    public List<KbSearchResult> search(String query, Integer topK, ArticleCaller caller) {
        // 先檢查權限，再檢查請求內容（與文章 API 相同的順序）
        articleService.requirePermission(ArticleAction.READ, caller);
        String text = validatedQuery(query);
        int limit = validatedTopK(topK);
        Filter.Expression filter = caller.roles().contains(EMPLOYEE_ROLE)
                ? new FilterExpressionBuilder().eq("sourceType", ARTICLE).build()
                : new FilterExpressionBuilder().in("sourceType", ARTICLE, TICKET).build();

        List<Document> documents = search(text, limit, filter);
        List<KbSearchResult> results = new ArrayList<>();
        for (Document document : documents) {
            KbSearchResult result = toResult(document);
            if (result == null) {
                continue;
            }
            // 索引刪除失敗時會殘留已刪文章的向量，回傳前濾掉
            if (ARTICLE.equals(result.sourceType()) && !articleRepository.existsById(result.sourceId())) {
                log.warn("知識庫命中的文章已不存在，已濾除：article={}", result.sourceId());
                continue;
            }
            results.add(result);
        }
        results.sort(Comparator.comparingDouble(KbSearchResult::score).reversed());
        return results;
    }

    private List<Document> search(String text, int limit, Filter.Expression filter) {
        try {
            return vectorStore.similaritySearch(SearchRequest.builder()
                    .query(text)
                    .topK(limit)
                    .filterExpression(filter)
                    .build());
        } catch (EmbeddingException e) {
            log.warn("知識庫搜尋失敗，type=EMBEDDING");
            throw unavailable();
        } catch (VectorStoreException e) {
            log.warn("知識庫搜尋失敗，type=CHROMA");
            throw unavailable();
        }
    }

    /** metadata 不完整的結果視為無效而略過（程式不應產生，但不因此讓搜尋失敗）。 */
    private static KbSearchResult toResult(Document document) {
        Map<String, Object> metadata = document.getMetadata();
        Object sourceType = metadata.get("sourceType");
        Object sourceId = metadata.get("sourceId");
        Object title = metadata.get("title");
        if (!(sourceType instanceof String type) || !(sourceId instanceof Number id)) {
            log.warn("知識庫搜尋結果的 metadata 不完整，已略過");
            return null;
        }
        double score = document.getScore() == null ? 0.0 : document.getScore();
        return new KbSearchResult(type, id.longValue(), title == null ? "" : title.toString(),
                document.getText(), score);
    }

    private static String validatedQuery(String query) {
        if (query == null) {
            throw invalid("query", "必填");
        }
        String text = query.strip();
        if (text.isEmpty()) {
            throw invalid("query", "不可空白");
        }
        if (text.codePointCount(0, text.length()) > MAX_QUERY_LENGTH) {
            throw invalid("query", "長度不可超過 " + MAX_QUERY_LENGTH + " 個字元");
        }
        return text;
    }

    private static int validatedTopK(Integer topK) {
        if (topK == null) {
            return DEFAULT_TOP_K;
        }
        if (topK < MIN_TOP_K || topK > MAX_TOP_K) {
            throw invalid("topK", "範圍為 " + MIN_TOP_K + " 到 " + MAX_TOP_K);
        }
        return topK;
    }

    private static BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, "請求內容驗證失敗", Map.of(field, message));
    }

    private static BusinessException unavailable() {
        return new BusinessException(ErrorCode.KB_SEARCH_UNAVAILABLE, "知識庫搜尋暫時不可用");
    }
}

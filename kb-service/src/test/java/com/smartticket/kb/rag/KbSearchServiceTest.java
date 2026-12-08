package com.smartticket.kb.rag;

import com.smartticket.kb.exception.BusinessException;
import com.smartticket.kb.exception.ErrorCode;
import com.smartticket.kb.repository.ArticleRepository;
import com.smartticket.kb.service.ArticleCaller;
import com.smartticket.kb.service.ArticleService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chroma.vectorstore.ChromaFilterExpressionConverter;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 知識庫搜尋的權限、Metadata Filtering、驗證與濾除已刪文章（architecture.md 5.1、9.2、9.3）。 */
@ExtendWith(OutputCaptureExtension.class)
class KbSearchServiceTest {

    private static final String ARTICLE_FILTER_EMPLOYEE = "{\"sourceType\": {\"$eq\": \"ARTICLE\"}}";
    private static final String ARTICLE_AND_TICKET_FILTER = "{\"sourceType\": {\"$in\": [\"ARTICLE\",\"TICKET\"]}}";

    private final KbVectorStore vectorStore = mock(KbVectorStore.class);
    private final ArticleRepository articleRepository = mock(ArticleRepository.class);
    private final ArticleService articleService =
            new ArticleService(articleRepository, mock(ApplicationEventPublisher.class));
    private final KbSearchService service =
            new KbSearchService(vectorStore, articleService, articleRepository);

    private static final ArticleCaller EMPLOYEE = new ArticleCaller(Set.of("EMPLOYEE"));
    private static final ArticleCaller ENGINEER = new ArticleCaller(Set.of("ENGINEER"));
    private static final ArticleCaller ADMIN = new ArticleCaller(Set.of("ADMIN"));

    // 權限與 Metadata Filtering

    @Test
    void employeeSearchesArticlesOnly() {
        service.search("印表機卡紙", null, EMPLOYEE);

        assertThat(filterOfLastSearch()).isEqualTo(ARTICLE_FILTER_EMPLOYEE);
    }

    @Test
    void engineerAndAdminSearchArticlesAndTickets() {
        service.search("印表機卡紙", null, ENGINEER);
        assertThat(filterOfLastSearch()).isEqualTo(ARTICLE_AND_TICKET_FILTER);

        service.search("印表機卡紙", null, ADMIN);
        assertThat(filterOfLastSearch()).isEqualTo(ARTICLE_AND_TICKET_FILTER);
    }

    @Test
    void missingOrMultipleBusinessRolesAreForbiddenBeforeAnySearch() {
        List<ArticleCaller> callers = List.of(
                new ArticleCaller(Set.of()),
                new ArticleCaller(Set.of("offline_access")),
                new ArticleCaller(Set.of("EMPLOYEE", "ENGINEER")));
        for (ArticleCaller caller : callers) {
            assertThatThrownBy(() -> service.search("查詢", null, caller))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        }
        verify(vectorStore, never()).similaritySearch(any(SearchRequest.class));
    }

    // 請求內容驗證

    @Test
    void blankOrMissingQueryIsRejectedAsValidationFailure() {
        for (String query : new String[]{null, "", "   \t "}) {
            assertThatThrownBy(() -> service.search(query, null, ENGINEER))
                    .isInstanceOfSatisfying(BusinessException.class, e -> {
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
                        assertThat(e.getFieldErrors()).containsKey("query");
                    });
        }
        verify(vectorStore, never()).similaritySearch(any(SearchRequest.class));
    }

    @Test
    void queryLengthIsCountedAfterTrimmingAndLimitedTo1000() {
        // 前後空白不計入長度：1000 個字加上空白仍合法
        service.search("  " + "字".repeat(1000) + "  ", null, ENGINEER);
        assertThat(lastSearchRequest().getQuery()).isEqualTo("字".repeat(1000));

        assertThatThrownBy(() -> service.search("字".repeat(1001), null, ENGINEER))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getFieldErrors()).containsKey("query"));
    }

    @Test
    void topKDefaultsToFourAndIsRangeChecked() {
        service.search("查詢", null, ENGINEER);
        assertThat(lastSearchRequest().getTopK()).isEqualTo(4);

        service.search("查詢", 10, ENGINEER);
        assertThat(lastSearchRequest().getTopK()).isEqualTo(10);

        for (int invalid : new int[]{0, 11}) {
            assertThatThrownBy(() -> service.search("查詢", invalid, ENGINEER))
                    .isInstanceOfSatisfying(BusinessException.class, e -> {
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
                        assertThat(e.getFieldErrors()).containsKey("topK");
                    });
        }
    }

    // 結果

    @Test
    void deletedArticlesAreFilteredOutWithWarningAndResultsAreSortedByScore(CapturedOutput output) {
        when(articleRepository.existsById(12L)).thenReturn(true);
        when(articleRepository.existsById(99L)).thenReturn(false);
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                hit("ARTICLE", 12L, "VPN", "段落甲", 0.5),
                hit("ARTICLE", 99L, "已刪除", "殘留段落", 0.95),
                hit("TICKET", 7L, "工單", "解法段落", 0.8)));

        List<KbSearchResult> results = service.search("連不上網路", null, ENGINEER);

        assertThat(results).extracting(KbSearchResult::sourceType, KbSearchResult::sourceId)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("TICKET", 7L),
                        org.assertj.core.groups.Tuple.tuple("ARTICLE", 12L));
        assertThat(results.get(1).content()).isEqualTo("段落甲");
        assertThat(results.get(1).title()).isEqualTo("VPN");
        assertThat(results.get(1).score()).isEqualTo(0.5);
        assertThat(output).contains("WARN").contains("article=99");
        // log 不記查詢文字與命中內容
        assertThat(output).doesNotContain("連不上網路").doesNotContain("殘留段落");
    }

    // 失敗

    @Test
    void embeddingOrChromaFailureBecomesServiceUnavailableWithoutLoggingQuery(CapturedOutput output) {
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenThrow(new EmbeddingException("embedding 失敗", null));

        assertThatThrownBy(() -> service.search("秘密查詢字串", null, ENGINEER))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.KB_SEARCH_UNAVAILABLE);
                    assertThat(e.getErrorCode().httpStatus().value()).isEqualTo(503);
                });
        assertThat(output).contains("type=EMBEDDING").doesNotContain("秘密查詢字串");

        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenThrow(new VectorStoreException("查詢向量失敗", null));
        assertThatThrownBy(() -> service.search("秘密查詢字串", null, ENGINEER))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.KB_SEARCH_UNAVAILABLE));
        assertThat(output).contains("type=CHROMA");
    }

    private static Document hit(String sourceType, long sourceId, String title, String text, double score) {
        return Document.builder()
                .id(sourceType + "-" + sourceId + "-0")
                .text(text)
                .metadata(Map.of("sourceType", sourceType, "sourceId", sourceId, "title", title, "chunkIndex", 0))
                .score(score)
                .build();
    }

    private SearchRequest lastSearchRequest() {
        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore, org.mockito.Mockito.atLeastOnce()).similaritySearch(captor.capture());
        return captor.getValue();
    }

    private String filterOfLastSearch() {
        return new ChromaFilterExpressionConverter().convertExpression(lastSearchRequest().getFilterExpression());
    }
}

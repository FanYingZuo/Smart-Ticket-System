package com.smartticket.kb.rag;

import com.smartticket.kb.entity.Article;
import com.smartticket.kb.exception.BusinessException;
import com.smartticket.kb.exception.ErrorCode;
import com.smartticket.kb.repository.ArticleRepository;
import com.smartticket.kb.service.ArticleAction;
import com.smartticket.kb.service.ArticleCaller;
import com.smartticket.kb.service.ArticleIndexEvent;
import com.smartticket.kb.service.ArticleService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 文章索引的寫入、刪除與補建（architecture.md 5.1）。向量庫以假物件取代。 */
@ExtendWith(OutputCaptureExtension.class)
class KbIndexServiceTest {

    private final KbVectorStore vectorStore = mock(KbVectorStore.class);
    private final ArticleRepository repository = mock(ArticleRepository.class);
    private final ArticleService articleService = mock(ArticleService.class);
    private final ArticleCaller admin = new ArticleCaller(Set.of("ADMIN"));

    private KbIndexService service() {
        return service(800);
    }

    private KbIndexService service(int chunkSize) {
        KbProperties properties = new KbProperties();
        properties.getIndex().setChunkSize(chunkSize);
        return new KbIndexService(vectorStore, repository, articleService, properties);
    }

    // 寫入與切段

    // 注意：TokenTextSplitter 會丟棄長度少於 minChunkLengthToEmbed 的段落；本服務已設為 1，
    // 因此短文章也會被索引（見 shortArticleIsStillIndexed）。

    @Test
    void shortArticleIsStillIndexedAsChunkZero() {
        service().sync(new ArticleIndexEvent(ArticleIndexEvent.Operation.CREATE, 12L, "重開機", "重開機", null));

        List<Document> documents = capturedAdd();
        assertThat(documents).hasSizeGreaterThanOrEqualTo(1);
        assertThat(documents.get(0).getId()).isEqualTo("ARTICLE-12-0");
        assertThat(documents.get(0).getText()).contains("重開機");
    }

    @Test
    void storedContentDoesNotContainTitleLine() {
        service().sync(new ArticleIndexEvent(ArticleIndexEvent.Operation.CREATE, 12L, "VPN 排查", "重開機", null));

        List<Document> documents = capturedAdd();
        assertThat(documents).isNotEmpty();
        for (Document document : documents) {
            assertThat(document.getText()).doesNotContain("標題：");
        }
    }

    @Test
    void createWritesChunkWithIdAndMetadataAndOmitsNullCategory() {
        service().sync(new ArticleIndexEvent(ArticleIndexEvent.Operation.CREATE, 12L, "VPN 排查", "短內容說明文字", null));

        List<Document> documents = capturedAdd();
        assertThat(documents).hasSize(1);
        Document document = documents.get(0);
        assertThat(document.getId()).isEqualTo("ARTICLE-12-0");
        assertThat(document.getText()).contains("短內容說明文字");
        assertThat(document.getMetadata())
                .containsEntry("sourceType", "ARTICLE")
                .containsEntry("sourceId", 12L)
                .containsEntry("title", "VPN 排查")
                .containsEntry("chunkIndex", 0);
        assertThat(document.getMetadata()).doesNotContainKey("category");
    }

    @Test
    void categoryIsKeptWhenPresent() {
        service().sync(new ArticleIndexEvent(ArticleIndexEvent.Operation.CREATE, 12L, "VPN", "內容說明文字", "network"));

        assertThat(capturedAdd().get(0).getMetadata()).containsEntry("category", "network");
    }

    @Test
    void longArticleIsSplitIntoSequentiallyNumberedChunks() {
        String content = "token ".repeat(300);

        service(20).sync(new ArticleIndexEvent(ArticleIndexEvent.Operation.CREATE, 12L, "長文", content, null));

        List<Document> documents = capturedAdd();
        assertThat(documents).hasSizeGreaterThan(1);
        for (int i = 0; i < documents.size(); i++) {
            assertThat(documents.get(i).getId()).isEqualTo("ARTICLE-12-" + i);
            assertThat(documents.get(i).getMetadata()).containsEntry("chunkIndex", i)
                    .containsEntry("title", "長文");
        }
    }

    @Test
    void updateDeletesAllVectorsOfTheArticleBeforeWritingNewChunks() {
        KbIndexService service = service();

        service.sync(new ArticleIndexEvent(ArticleIndexEvent.Operation.UPDATE, 12L, "VPN", "新內容", "network"));

        InOrder order = inOrder(vectorStore);
        order.verify(vectorStore).delete(any(Filter.Expression.class));
        order.verify(vectorStore).add(anyList());
    }

    @Test
    void deleteOnlyRemovesVectors() {
        service().sync(ArticleIndexEvent.deleted(12L));

        verify(vectorStore).delete(any(Filter.Expression.class));
        verify(vectorStore, never()).add(anyList());
    }

    // 失敗處理

    @Test
    void embeddingFailureIsLoggedAsErrorWithoutContentAndDoesNotThrow(CapturedOutput output) {
        doThrow(new EmbeddingException("embedding 失敗", null)).when(vectorStore).add(anyList());

        service().sync(new ArticleIndexEvent(ArticleIndexEvent.Operation.CREATE, 12L, "VPN排查標題",
                "SECRETCONTENT", null));

        assertThat(output)
                .contains("ERROR")
                .contains("article=12", "operation=CREATE", "type=EMBEDDING")
                .doesNotContain("SECRETCONTENT")
                .doesNotContain("VPN排查標題");
    }

    @Test
    void chromaFailureOnDeleteIsLoggedAndDoesNotThrow(CapturedOutput output) {
        doThrow(new VectorStoreException("刪除向量失敗", null)).when(vectorStore).delete(any(Filter.Expression.class));

        service().sync(ArticleIndexEvent.deleted(12L));

        assertThat(output).contains("article=12", "operation=DELETE", "type=CHROMA");
    }

    // 補建

    @Test
    void rebuildAllDeletesArticleVectorsFirstThenIndexesEveryArticleAndCountsFailures() {
        when(repository.findAll()).thenReturn(List.of(
                article(1L, "甲", "內容甲", null), article(2L, "乙", "內容乙", null), article(3L, "丙", "內容丙", null)));
        doNothing().doThrow(new EmbeddingException("embedding 失敗", null)).doNothing()
                .when(vectorStore).add(anyList());

        ReindexResult result = service().rebuildAll();

        assertThat(result).isEqualTo(new ReindexResult(2, 1));
        InOrder order = inOrder(vectorStore);
        order.verify(vectorStore).delete(any(Filter.Expression.class));
        order.verify(vectorStore, times(3)).add(anyList());
    }

    @Test
    void rebuildAllPropagatesWhenVectorStoreCannotDelete() {
        doThrow(new VectorStoreException("刪除向量失敗", null)).when(vectorStore).delete(any(Filter.Expression.class));

        assertThatThrownBy(() -> service().rebuildAll()).isInstanceOf(VectorStoreException.class);
        verify(vectorStore, never()).add(anyList());
    }

    @Test
    void reindexRequiresAdminAndReturnsAllArticlesAsFailedWhenVectorStoreIsDown() {
        doThrow(new VectorStoreException("刪除向量失敗", null)).when(vectorStore).delete(any(Filter.Expression.class));
        when(repository.count()).thenReturn(3L);

        ReindexResult result = service().reindex(admin);

        assertThat(result).isEqualTo(new ReindexResult(0, 3));
        verify(articleService).requirePermission(ArticleAction.REINDEX, admin);
    }

    @Test
    void backfillDoesNothingWhenArticleVectorsAlreadyExist() {
        when(vectorStore.hasDocuments(any(Filter.Expression.class))).thenReturn(true);

        assertThat(service().backfillIfEmpty()).isFalse();
        verify(vectorStore, never()).delete(any(Filter.Expression.class));
    }

    @Test
    void backfillRebuildsWhenNoArticleVectorExists() {
        when(vectorStore.hasDocuments(any(Filter.Expression.class))).thenReturn(false);
        when(repository.findAll()).thenReturn(List.of(article(1L, "甲", "內容甲", null)));

        assertThat(service().backfillIfEmpty()).isTrue();
        verify(vectorStore).delete(any(Filter.Expression.class));
        verify(vectorStore).add(anyList());
    }

    @Test
    void reindexWaitsForARunningRebuildInsteadOfRunningConcurrently() throws Exception {
        KbIndexService service = service();
        CountDownLatch insideFirst = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        when(repository.findAll()).thenAnswer(invocation -> {
            insideFirst.countDown();
            releaseFirst.await(5, TimeUnit.SECONDS);
            return List.of();
        });

        Thread first = new Thread(service::rebuildAll);
        first.start();
        insideFirst.await(5, TimeUnit.SECONDS);
        Thread second = new Thread(service::rebuildAll);
        second.start();
        Thread.sleep(200);

        // 第二個補建在第一個完成前不得開始（不會再刪除向量）
        verify(vectorStore, times(1)).delete(any(Filter.Expression.class));
        releaseFirst.countDown();
        first.join(5_000);
        second.join(5_000);
        verify(vectorStore, times(2)).delete(any(Filter.Expression.class));
    }

    @Test
    void reindexChecksPermissionBeforeTouchingVectorStore() {
        ArticleCaller engineer = new ArticleCaller(Set.of("ENGINEER"));
        doThrow(new BusinessException(ErrorCode.FORBIDDEN, "沒有權限執行此操作"))
                .when(articleService).requirePermission(ArticleAction.REINDEX, engineer);

        assertThatThrownBy(() -> service().reindex(engineer)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(vectorStore);
    }

    @SuppressWarnings("unchecked")
    private List<Document> capturedAdd() {
        ArgumentCaptor<List<Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(captor.capture());
        return captor.getValue();
    }

    private static Article article(Long id, String title, String content, String category) {
        Article article = new Article();
        article.setId(id);
        article.setTitle(title);
        article.setContent(content);
        article.setCategory(category);
        return article;
    }
}

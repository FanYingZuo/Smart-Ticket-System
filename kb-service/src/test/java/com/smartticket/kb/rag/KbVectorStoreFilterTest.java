package com.smartticket.kb.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.smartticket.kb.repository.ArticleRepository;
import com.smartticket.kb.service.ArticleCaller;
import com.smartticket.kb.service.ArticleService;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 驗證 Metadata Filtering 經 KbVectorStore 轉成 Chroma where 條件後的 JSON（architecture.md 5.1、9.2）。
 *
 * <p>使用真實的 KbVectorStore 與 KbSearchService，只把 Chroma 換成 {@link FakeChroma}，
 * 因此斷言的是正式程式實際送出的 where，而不是測試自己組出來的 Filter。
 * 不連真實 Chroma 或 OpenAI，不需金鑰。
 */
class KbVectorStoreFilterTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private FakeChroma chroma;
    private ArticleRepository articleRepository;
    private KbSearchService searchService;

    @BeforeEach
    void setUp() throws IOException {
        chroma = new FakeChroma();
        chroma.collectionExists(true);
        articleRepository = mock(ArticleRepository.class);
        when(articleRepository.existsById(any())).thenReturn(true);

        ChromaClient client = new ChromaClient(RagConfig.chromaRestClient(chroma.url()),
                "default_tenant", "default_database", mapper);
        KbVectorStore store = new KbVectorStore(client, new ZeroEmbedding(), mapper);
        ArticleService articleService = new ArticleService(articleRepository, mock(ApplicationEventPublisher.class));
        searchService = new KbSearchService(store, articleService, articleRepository);
    }

    @AfterEach
    void tearDown() {
        chroma.close();
    }

    @Test
    void engineerFilterBecomesInClauseInChromaWhere() throws Exception {
        chroma.queryResponse("""
                {"ids":[["TICKET-7-0"]],"documents":[["解法"]],
                 "metadatas":[[{"sourceType":"TICKET","sourceId":7,"title":"工單","chunkIndex":0}]],
                 "distances":[[0.2]]}
                """);

        searchService.search("印表機卡紙", null, new ArticleCaller(Set.of("ENGINEER")));

        JsonNode where = lastQueryWhere();
        JsonNode in = where.path("sourceType").path("$in");
        assertThat(in.isArray()).isTrue();
        assertThat(in).hasSize(2);
        assertThat(in.get(0).asText()).isEqualTo("ARTICLE");
        assertThat(in.get(1).asText()).isEqualTo("TICKET");
        assertThat(where.path("sourceType").has("$eq")).isFalse();
    }

    @Test
    void employeeFilterBecomesEqClauseInChromaWhere() throws Exception {
        searchService.search("印表機卡紙", null, new ArticleCaller(Set.of("EMPLOYEE")));

        JsonNode where = lastQueryWhere();
        assertThat(where.path("sourceType").path("$eq").asText()).isEqualTo("ARTICLE");
        assertThat(where.path("sourceType").has("$in")).isFalse();
    }

    @Test
    void filterConverterOutputMatchesDirectInAndEqExpressions() throws Exception {
        // 直接以 Filter 物件透過 KbVectorStore 送出，確認 IN 與 EQ 的 JSON 結構
        KbVectorStore store = new KbVectorStore(
                new ChromaClient(RagConfig.chromaRestClient(chroma.url()), "default_tenant",
                        "default_database", mapper),
                new ZeroEmbedding(), mapper);
        Filter.Expression in = new FilterExpressionBuilder().in("sourceType", "ARTICLE", "TICKET").build();
        Filter.Expression eq = new FilterExpressionBuilder().eq("sourceType", "ARTICLE").build();

        store.similaritySearch(SearchRequest.builder().query("q").topK(1).filterExpression(in).build());
        JsonNode inWhere = lastQueryWhere();
        store.similaritySearch(SearchRequest.builder().query("q").topK(1).filterExpression(eq).build());
        JsonNode eqWhere = lastQueryWhere();

        assertThat(inWhere.path("sourceType").path("$in")).hasSize(2);
        assertThat(eqWhere.path("sourceType").path("$eq").asText()).isEqualTo("ARTICLE");
    }

    private JsonNode lastQueryWhere() throws IOException {
        List<FakeChroma.Request> queries = new ArrayList<>();
        for (FakeChroma.Request request : chroma.requests()) {
            if (request.path().endsWith("/query")) {
                queries.add(request);
            }
        }
        assertThat(queries).isNotEmpty();
        return mapper.readTree(queries.get(queries.size() - 1).body()).path("where");
    }

    /** 固定回傳三維向量，不呼叫任何外部服務。 */
    private static final class ZeroEmbedding implements EmbeddingModel {

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> results = new ArrayList<>();
            for (int i = 0; i < request.getInstructions().size(); i++) {
                results.add(new Embedding(new float[]{1f, 0f, 0f}, i));
            }
            return new EmbeddingResponse(results);
        }

        @Override
        public float[] embed(Document document) {
            return new float[]{1f, 0f, 0f};
        }

        @Override
        public int dimensions() {
            return 3;
        }
    }
}

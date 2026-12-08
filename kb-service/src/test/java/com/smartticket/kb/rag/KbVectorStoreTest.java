package com.smartticket.kb.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** KbVectorStore 直接呼叫 Chroma v2 REST（architecture.md 5.1）：延後連線、cosine、失敗不快取。 */
class KbVectorStoreTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private FakeChroma chroma;
    private FakeEmbedding embedding;

    @BeforeEach
    void setUp() throws IOException {
        chroma = new FakeChroma();
        embedding = new FakeEmbedding();
    }

    @AfterEach
    void tearDown() {
        chroma.close();
    }

    @Test
    void constructionDoesNotTouchChroma() {
        store(chroma.url(), embedding);

        assertThat(chroma.requests()).isEmpty();
    }

    @Test
    void firstUseCreatesCosineCollectionAndLaterCallsReuseItsId() throws Exception {
        KbVectorStore store = store(chroma.url(), embedding);

        store.add(List.of(article("ARTICLE-12-0", "內容一", "VPN")));
        store.add(List.of(article("ARTICLE-12-1", "內容二", "VPN")));

        List<FakeChroma.Request> requests = chroma.requests();
        assertThat(requests.get(0).method()).isEqualTo("GET");
        assertThat(requests.get(0).path()).isEqualTo(FakeChroma.COLLECTION_PATH);
        assertThat(requests.get(1).method()).isEqualTo("POST");
        assertThat(requests.get(1).path()).endsWith("/collections");
        JsonNode create = mapper.readTree(requests.get(1).body());
        assertThat(create.path("name").asText()).isEqualTo("smart_ticket_kb");
        assertThat(create.path("metadata").path("hnsw:space").asText()).isEqualTo("cosine");
        // 之後的寫入都用 collection id，不用名稱
        assertThat(requests.get(2).path()).isEqualTo(FakeChroma.COLLECTION_PATH.replace("smart_ticket_kb",
                FakeChroma.COLLECTION_ID) + "/upsert");
        // 第二次寫入不再查詢或建立 collection
        assertThat(requests).hasSize(4);
        assertThat(requests.get(3).path()).endsWith("/upsert");
    }

    @Test
    void embeddingInputCarriesTitleLineButStoredTextDoesNot() throws Exception {
        KbVectorStore store = store(chroma.url(), embedding);

        store.add(List.of(article("ARTICLE-12-0", "重新啟動路由器", "VPN 排查")));

        assertThat(embedding.inputs).containsExactly("標題：VPN 排查\n重新啟動路由器");
        JsonNode upsert = mapper.readTree(lastRequest("/upsert").body());
        assertThat(upsert.path("documents").get(0).asText()).isEqualTo("重新啟動路由器");
        assertThat(upsert.path("ids").get(0).asText()).isEqualTo("ARTICLE-12-0");
        assertThat(upsert.path("metadatas").get(0).path("sourceId").asLong()).isEqualTo(12L);
        assertThat(upsert.path("embeddings").get(0)).hasSize(3);
    }

    @Test
    void chromaFailureIsWrappedAndNextCallTriesAgain() {
        KbVectorStore store = store(chroma.url(), embedding);
        chroma.failWithStatus(500);

        assertThatThrownBy(() -> store.add(List.of(article("ARTICLE-12-0", "內容", "VPN"))))
                .isInstanceOf(VectorStoreException.class);

        // 初始化失敗不快取：Chroma 恢復後下次呼叫會重新查詢並建立
        chroma.failWithStatus(0);
        store.add(List.of(article("ARTICLE-12-0", "內容", "VPN")));

        assertThat(chroma.requests().stream().filter(r -> r.method().equals("GET")).count()).isEqualTo(2);
        assertThat(lastRequest("/upsert")).isNotNull();
    }

    @Test
    void embeddingFailureIsReportedAsEmbeddingExceptionBeforeChromaIsCalled() {
        KbVectorStore store = store(chroma.url(), embedding);
        embedding.failure = new IllegalStateException("no key");

        assertThatThrownBy(() -> store.add(List.of(article("ARTICLE-12-0", "內容", "VPN"))))
                .isInstanceOf(EmbeddingException.class);
        assertThat(chroma.requests()).isEmpty();
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void connectionRefusedIsReportedAsVectorStoreException() throws IOException {
        // 用 ServerSocket 取得埠後立即關閉，確定沒有程序在監聽。
        // 注意：HttpServer 若未 start() 就 stop()，埠仍會接受連線且永不回應，會造成測試卡住。
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = probe.getLocalPort();
        }
        KbVectorStore store = store("http://127.0.0.1:" + port, embedding);

        assertThatThrownBy(() -> store.add(List.of(article("ARTICLE-12-0", "內容", "VPN"))))
                .isInstanceOf(VectorStoreException.class);
    }

    @Test
    void searchScoreIsOneMinusDistanceAndResultsAreSortedByScore() throws Exception {
        chroma.collectionExists(true);
        chroma.queryResponse("""
                {"ids":[["ARTICLE-12-0","TICKET-7-0"]],
                 "documents":[["段落A","段落B"]],
                 "metadatas":[[{"sourceType":"ARTICLE","sourceId":12,"title":"VPN","chunkIndex":0},
                               {"sourceType":"TICKET","sourceId":7,"title":"工單","chunkIndex":0}]],
                 "distances":[[0.3,0.1]]}
                """);
        KbVectorStore store = store(chroma.url(), embedding);

        List<Document> results = store.similaritySearch(SearchRequest.builder()
                .query("連不上網路").topK(4)
                .filterExpression(new FilterExpressionBuilder().in("sourceType", "ARTICLE", "TICKET").build())
                .build());

        assertThat(results).extracting(Document::getId).containsExactly("TICKET-7-0", "ARTICLE-12-0");
        assertThat(results.get(0).getScore()).isCloseTo(0.9, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(results.get(1).getScore()).isCloseTo(0.7, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(results.get(1).getText()).isEqualTo("段落A");
        assertThat(results.get(1).getMetadata()).containsEntry("sourceType", "ARTICLE");

        JsonNode query = mapper.readTree(lastRequest("/query").body());
        assertThat(query.path("where").path("sourceType").path("$in").toString())
                .isEqualTo("[\"ARTICLE\",\"TICKET\"]");
        assertThat(query.path("n_results").asInt()).isEqualTo(4);
        assertThat(embedding.inputs).containsExactly("連不上網路");
    }

    @Test
    void deleteByFilterSendsWhereClauseWithSourceTypeAndSourceId() throws Exception {
        chroma.collectionExists(true);
        KbVectorStore store = store(chroma.url(), embedding);

        FilterExpressionBuilder builder = new FilterExpressionBuilder();
        store.delete(builder.and(builder.eq("sourceType", "ARTICLE"), builder.eq("sourceId", 12L)).build());

        JsonNode delete = mapper.readTree(lastRequest("/delete").body());
        assertThat(delete.path("where").path("$and")).hasSize(2);
        assertThat(delete.path("where").path("$and").get(1).path("sourceId").path("$eq").asLong()).isEqualTo(12L);
    }

    @Test
    void hasDocumentsAsksChromaForOneMatchingRecord() throws Exception {
        chroma.collectionExists(true);
        chroma.getResponse("{\"ids\":[\"ARTICLE-12-0\"]}");
        KbVectorStore store = store(chroma.url(), embedding);

        boolean found = store.hasDocuments(new FilterExpressionBuilder().eq("sourceType", "ARTICLE").build());

        assertThat(found).isTrue();
        JsonNode get = mapper.readTree(lastRequest("/get").body());
        assertThat(get.path("limit").asInt()).isEqualTo(1);
        assertThat(get.path("where").path("sourceType").path("$eq").asText()).isEqualTo("ARTICLE");
    }

    private KbVectorStore store(String url, EmbeddingModel model) {
        ChromaClient client = new ChromaClient(RagConfig.chromaRestClient(url),
                "default_tenant", "default_database", mapper);
        return new KbVectorStore(client, model, mapper);
    }

    private FakeChroma.Request lastRequest(String pathSuffix) {
        List<FakeChroma.Request> matches = new ArrayList<>();
        for (FakeChroma.Request request : chroma.requests()) {
            if (request.path().endsWith(pathSuffix)) {
                matches.add(request);
            }
        }
        assertThat(matches).isNotEmpty();
        return matches.get(matches.size() - 1);
    }

    private static Document article(String id, String text, String title) {
        return Document.builder()
                .id(id)
                .text(text)
                .metadata(new java.util.HashMap<>(Map.of("sourceType", "ARTICLE", "sourceId", 12L,
                        "title", title, "chunkIndex", 0)))
                .build();
    }

    /** 記錄 embedding 的輸入；固定回傳三維向量。 */
    static final class FakeEmbedding implements EmbeddingModel {

        final List<String> inputs = new ArrayList<>();
        volatile RuntimeException failure;

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            if (failure != null) {
                throw failure;
            }
            List<Embedding> results = new ArrayList<>();
            for (String text : request.getInstructions()) {
                inputs.add(text);
                results.add(new Embedding(new float[]{1f, 0f, 0f}, results.size()));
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

package com.smartticket.kb.rag;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chroma.vectorstore.ChromaFilterExpressionConverter;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知識庫的向量庫，實作 Spring AI 的 {@link VectorStore} 介面，直接呼叫 Chroma v2 REST API（architecture.md 5.1）。
 *
 * <p>不使用 Spring AI 的 ChromaVectorStore：1.0.0 與 1.0.3 都以名稱寫入或刪除，Chroma 1.5.9 拒絕；
 * 且建立 collection 時不設 cosine。本類別為：
 * <ul>
 *   <li>collection 以 cosine 建立，score = 1 − cosine distance。</li>
 *   <li>第一次使用時才連線、查詢或建立 collection（啟動不依賴 Chroma）。失敗不快取，下次再試。</li>
 *   <li>寫入前以 {@code 標題：…} 作為 embedding 的輸入，儲存的段落文字不含該行。</li>
 * </ul>
 * 失敗一律丟出 {@link EmbeddingException} 或 {@link VectorStoreException}，由呼叫端決定如何處理。
 */
public class KbVectorStore implements VectorStore {

    /** 單一 collection 名稱（architecture.md 5.1） */
    public static final String COLLECTION_NAME = "smart_ticket_kb";
    static final String TITLE_PREFIX = "標題：";
    private static final String HNSW_SPACE = "hnsw:space";
    private static final String COSINE = "cosine";

    private final ChromaClient chroma;
    private final EmbeddingModel embeddingModel;
    private final ObjectMapper objectMapper;
    private final ChromaFilterExpressionConverter filterConverter = new ChromaFilterExpressionConverter();
    private final Object initLock = new Object();
    private volatile String collectionId;

    KbVectorStore(ChromaClient chroma, EmbeddingModel embeddingModel, ObjectMapper objectMapper) {
        this.chroma = chroma;
        this.embeddingModel = embeddingModel;
        this.objectMapper = objectMapper;
    }

    @Override
    public void add(List<Document> documents) {
        if (documents.isEmpty()) {
            return;
        }
        List<String> embeddingTexts = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        List<Map<String, Object>> metadatas = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (Document document : documents) {
            embeddingTexts.add(embeddingText(document));
            ids.add(document.getId());
            metadatas.add(new LinkedHashMap<>(document.getMetadata()));
            texts.add(document.getText());
        }
        List<float[]> embeddings = embed(embeddingTexts);
        chroma.upsert(ensureCollection(), ids, embeddings, metadatas, texts);
    }

    @Override
    public void delete(List<String> idList) {
        chroma.delete(ensureCollection(), idList);
    }

    @Override
    public void delete(Filter.Expression filterExpression) {
        chroma.deleteWhere(ensureCollection(), where(filterExpression));
    }

    /**
     * 依 query 的文字做相似度檢索。score = 1 − cosine distance，越大越相關，依 score 由高到低排列。
     * kb-service 不套用相關度門檻，因此忽略 {@link SearchRequest#getSimilarityThreshold()}。
     */
    @Override
    public List<Document> similaritySearch(SearchRequest request) {
        float[] queryEmbedding = embed(List.of(request.getQuery())).get(0);
        JsonNode where = request.getFilterExpression() == null ? null : where(request.getFilterExpression());
        List<ChromaClient.QueryHit> hits = chroma.query(ensureCollection(), queryEmbedding, request.getTopK(), where);
        List<Document> documents = new ArrayList<>();
        for (ChromaClient.QueryHit hit : hits) {
            documents.add(Document.builder()
                    .id(hit.id())
                    .text(hit.document())
                    .metadata(hit.metadata())
                    .score(1.0 - hit.distance())
                    .build());
        }
        documents.sort((a, b) -> Double.compare(b.getScore(), a.getScore()));
        return documents;
    }

    /** 是否至少有一筆向量符合條件。供啟動補索引判斷。 */
    public boolean hasDocuments(Filter.Expression filterExpression) {
        return chroma.exists(ensureCollection(), where(filterExpression));
    }

    /** 第一次使用時查詢或建立 collection；失敗時丟出 VectorStoreException，下次呼叫會再試。 */
    String ensureCollection() {
        String id = collectionId;
        if (id != null) {
            return id;
        }
        synchronized (initLock) {
            if (collectionId == null) {
                collectionId = chroma.findOrCreateCollection(COLLECTION_NAME, Map.of(HNSW_SPACE, COSINE));
            }
            return collectionId;
        }
    }

    static String embeddingText(Document document) {
        Object title = document.getMetadata().get("title");
        return title == null ? document.getText() : TITLE_PREFIX + title + "\n" + document.getText();
    }

    private List<float[]> embed(List<String> texts) {
        try {
            return embeddingModel.embed(texts);
        } catch (RuntimeException e) {
            throw new EmbeddingException("embedding 失敗", e);
        }
    }

    private JsonNode where(Filter.Expression filterExpression) {
        try {
            return objectMapper.readTree(filterConverter.convertExpression(filterExpression));
        } catch (JsonProcessingException e) {
            // 轉換器輸出的是固定格式的 JSON，這裡出錯代表程式錯誤
            throw new IllegalStateException("無法轉換過濾條件", e);
        }
    }
}

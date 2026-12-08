package com.smartticket.kb.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Chroma v2 REST API 的最小呼叫集合（architecture.md 5.1）。
 * 資料操作的路徑一律使用 collection id，不使用 collection 名稱：Chroma 1.5.9 會拒絕以名稱寫入或刪除
 * （400 "Collection ID is not a valid UUIDv4"）。這是改用自寫 VectorStore 的原因，見 docs/log.md。
 * 所有失敗都轉為 {@link VectorStoreException}，訊息不含 Chroma 的回應原文。
 */
final class ChromaClient {

    private static final String COLLECTIONS = "/api/v2/tenants/{tenant}/databases/{database}/collections";
    private static final String COLLECTION = COLLECTIONS + "/{collection}";

    /** 查詢結果的一筆 */
    record QueryHit(String id, String document, Map<String, Object> metadata, double distance) {
    }

    private final RestClient restClient;
    private final String tenant;
    private final String database;
    private final ObjectMapper objectMapper;

    ChromaClient(RestClient restClient, String tenant, String database, ObjectMapper objectMapper) {
        this.restClient = restClient;
        this.tenant = tenant;
        this.database = database;
        this.objectMapper = objectMapper;
    }

    /** 依名稱查 collection；不存在時回傳空值。 */
    Optional<String> findCollectionId(String name) {
        try {
            JsonNode body = restClient.get()
                    .uri(COLLECTION, tenant, database, name)
                    .retrieve()
                    .body(JsonNode.class);
            return Optional.of(requireText(body, "id", "查詢 collection"));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (RestClientException e) {
            throw new VectorStoreException("查詢 collection 失敗", e);
        }
    }

    /** 建立 collection，回傳 id。 */
    String createCollection(String name, Map<String, Object> metadata) {
        JsonNode body = call("建立 collection", () -> restClient.post()
                .uri(COLLECTIONS, tenant, database)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("name", name, "metadata", metadata))
                .retrieve()
                .body(JsonNode.class));
        return requireText(body, "id", "建立 collection");
    }

    /** 查到就用既有的，否則建立；建立時 metadata 須含 hnsw:space（cosine）。 */
    String findOrCreateCollection(String name, Map<String, Object> metadata) {
        return findCollectionId(name).orElseGet(() -> createCollection(name, metadata));
    }

    void upsert(String collectionId, List<String> ids, List<float[]> embeddings,
                List<Map<String, Object>> metadatas, List<String> documents) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ids", ids);
        body.put("embeddings", embeddings);
        body.put("metadatas", metadatas);
        body.put("documents", documents);
        call("寫入向量", () -> restClient.post()
                .uri(COLLECTION + "/upsert", tenant, database, collectionId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity());
    }

    /** @param where Chroma 的 where 條件，null 表示不限 */
    List<QueryHit> query(String collectionId, float[] embedding, int nResults, JsonNode where) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query_embeddings", List.of(embedding));
        body.put("n_results", nResults);
        if (where != null) {
            body.put("where", where);
        }
        body.put("include", List.of("documents", "metadatas", "distances"));
        JsonNode response = call("查詢向量", () -> restClient.post()
                .uri(COLLECTION + "/query", tenant, database, collectionId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class));
        return parseHits(response);
    }

    void delete(String collectionId, List<String> ids) {
        if (ids.isEmpty()) {
            return;
        }
        call("刪除向量", () -> restClient.post()
                .uri(COLLECTION + "/delete", tenant, database, collectionId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("ids", ids))
                .retrieve()
                .toBodilessEntity());
    }

    void deleteWhere(String collectionId, JsonNode where) {
        call("依條件刪除向量", () -> restClient.post()
                .uri(COLLECTION + "/delete", tenant, database, collectionId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("where", where))
                .retrieve()
                .toBodilessEntity());
    }

    /** 是否至少有一筆符合條件的資料。 */
    boolean exists(String collectionId, JsonNode where) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("where", where);
        body.put("limit", 1);
        body.put("include", List.of());
        JsonNode response = call("檢查向量是否存在", () -> restClient.post()
                .uri(COLLECTION + "/get", tenant, database, collectionId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class));
        return response != null && response.path("ids").size() > 0;
    }

    private List<QueryHit> parseHits(JsonNode response) {
        if (response == null) {
            throw new VectorStoreException("查詢向量失敗：回應為空", null);
        }
        JsonNode ids = response.path("ids").path(0);
        JsonNode documents = response.path("documents").path(0);
        JsonNode metadatas = response.path("metadatas").path(0);
        JsonNode distances = response.path("distances").path(0);
        List<QueryHit> hits = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            Map<String, Object> metadata = objectMapper.convertValue(metadatas.get(i), Map.class);
            hits.add(new QueryHit(ids.get(i).asText(), documents.get(i).asText(),
                    metadata == null ? Map.of() : metadata, distances.get(i).asDouble()));
        }
        return hits;
    }

    private static String requireText(JsonNode body, String field, String operation) {
        String value = body == null ? "" : body.path(field).asText("");
        if (value.isEmpty()) {
            throw new VectorStoreException(operation + "失敗：回應缺少 " + field, null);
        }
        return value;
    }

    /** 把 REST 例外統一轉為 VectorStoreException；訊息只含操作名稱。 */
    private static <T> T call(String operation, Supplier<T> action) {
        try {
            return action.get();
        } catch (RestClientException e) {
            throw new VectorStoreException(operation + "失敗", e);
        }
    }
}

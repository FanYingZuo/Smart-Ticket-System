package com.smartticket.kb.rag;

import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 相似歷史工單的寫入（architecture.md 5.1「相似歷史工單」）。只收結案（CLOSED）的工單，
 * 寫入與文章共用的 collection，metadata sourceType 為 TICKET。
 *
 * <p>內容組合：描述；有解法摘要時再接換行與「解法：」加解法。標題不放在內容中，只放在 metadata 與
 * 「標題：…」前綴（embedding 輸入，由 {@link KbVectorStore} 加上）。描述與解法皆為空時不寫入，只刪除既有向量。
 *
 * <p>冪等：每次先刪除該工單全部 TICKET 向量，再寫入新段落；重複收到同一事件結果相同。
 * 失敗丟出 {@link EmbeddingException} 或 {@link VectorStoreException}，由消費端重試，不在這裡吸收。
 * 不記錄工單內容，log 由呼叫端只記工單 id 與失敗類型。
 */
@Service
public class TicketIndexService {

    static final String SOURCE_TYPE_TICKET = "TICKET";
    static final String RESOLUTION_LABEL = "解法：";

    private final KbVectorStore vectorStore;
    private final TokenTextSplitter splitter;

    public TicketIndexService(KbVectorStore vectorStore, KbProperties properties) {
        this.vectorStore = vectorStore;
        this.splitter = new TokenTextSplitter(properties.getIndex().getChunkSize(),
                KbIndexService.MIN_CHUNK_SIZE_CHARS, KbIndexService.MIN_CHUNK_LENGTH_TO_EMBED,
                KbIndexService.MAX_NUM_CHUNKS, KbIndexService.KEEP_SEPARATOR);
    }

    /**
     * 結案工單的整批取代：先刪除該工單的全部 TICKET 向量，再寫入新段落。
     *
     * @param category   沒有分類時為 null（metadata 省略）
     * @param description 工單描述，可為 null
     * @param resolution 解法摘要，可為 null
     */
    public void replaceTicket(Long ticketId, String title, String category, String description, String resolution) {
        FilterExpressionBuilder builder = new FilterExpressionBuilder();
        vectorStore.delete(builder.and(
                builder.eq("sourceType", SOURCE_TYPE_TICKET),
                builder.eq("sourceId", ticketId)).build());
        String content = content(description, resolution);
        if (content == null) {
            return;
        }
        List<Document> chunks = splitter.apply(List.of(Document.builder().text(content).build()));
        List<Document> documents = new ArrayList<>();
        for (int chunkIndex = 0; chunkIndex < chunks.size(); chunkIndex++) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("sourceType", SOURCE_TYPE_TICKET);
            metadata.put("sourceId", ticketId);
            metadata.put("title", title);
            // 沒有分類時省略，Spring AI 的 metadata 不接受 null
            if (category != null && !category.isBlank()) {
                metadata.put("category", category);
            }
            metadata.put("chunkIndex", chunkIndex);
            documents.add(Document.builder()
                    .id(vectorId(ticketId, chunkIndex))
                    .text(chunks.get(chunkIndex).getText())
                    .metadata(metadata)
                    .build());
        }
        vectorStore.add(documents);
    }

    /**
     * 儲存與檢索用的內容（不含標題行）。描述與解法皆為空時回傳 null（不寫入）。
     * 解法為 null 時省略「解法：」段。
     */
    static String content(String description, String resolution) {
        boolean hasDescription = description != null && !description.isBlank();
        boolean hasResolution = resolution != null && !resolution.isBlank();
        if (hasDescription && hasResolution) {
            return description + "\n" + RESOLUTION_LABEL + resolution;
        }
        if (hasDescription) {
            return description;
        }
        if (hasResolution) {
            return RESOLUTION_LABEL + resolution;
        }
        return null;
    }

    /** 向量 id 格式：{sourceType}-{sourceId}-{chunkIndex}，例如 TICKET-7-0（architecture.md 5.1）。 */
    static String vectorId(Long ticketId, int chunkIndex) {
        return SOURCE_TYPE_TICKET + "-" + ticketId + "-" + chunkIndex;
    }
}

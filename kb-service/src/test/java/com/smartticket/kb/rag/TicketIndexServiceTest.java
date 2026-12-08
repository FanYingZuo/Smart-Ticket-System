package com.smartticket.kb.rag;

import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** 相似歷史工單的寫入（architecture.md 5.1「相似歷史工單」）。向量庫以假物件取代。 */
class TicketIndexServiceTest {

    private final KbVectorStore vectorStore = mock(KbVectorStore.class);

    private TicketIndexService service(int chunkSize) {
        KbProperties properties = new KbProperties();
        properties.getIndex().setChunkSize(chunkSize);
        return new TicketIndexService(vectorStore, properties);
    }

    /** 與服務使用的刪除條件相同：sourceType 為 TICKET 且 sourceId 相符。 */
    private static Filter.Expression ticketFilter(long ticketId) {
        FilterExpressionBuilder builder = new FilterExpressionBuilder();
        return builder.and(builder.eq("sourceType", "TICKET"), builder.eq("sourceId", ticketId)).build();
    }

    @SuppressWarnings("unchecked")
    private List<Document> capturedAdd() {
        ArgumentCaptor<List<Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(captor.capture());
        return captor.getValue();
    }

    /** 寫入前先刪除該工單的全部 TICKET 向量。 */
    @Test
    void deletesExistingTicketVectors_beforeAdding() {
        service(800).replaceTicket(7L, "標題", "NETWORK", "描述", "解法");

        InOrder order = inOrder(vectorStore);
        order.verify(vectorStore).delete(ticketFilter(7L));
        order.verify(vectorStore).add(anyList());
    }

    /** 同一事件重複處理：刪除條件相同、寫入的向量 id 與內容相同（冪等）。 */
    @Test
    void repeatedCall_producesSameDeleteAndSameVectors() {
        TicketIndexService service = service(800);

        service.replaceTicket(7L, "標題", "NETWORK", "描述", "解法");
        service.replaceTicket(7L, "標題", "NETWORK", "描述", "解法");

        verify(vectorStore, times(2)).delete(ticketFilter(7L));
        ArgumentCaptor<List<Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore, times(2)).add(captor.capture());
        List<Tuple> first = captor.getAllValues().get(0).stream()
                .map(d -> Tuple.tuple(d.getId(), d.getText())).toList();
        List<Tuple> second = captor.getAllValues().get(1).stream()
                .map(d -> Tuple.tuple(d.getId(), d.getText())).toList();
        assertThat(second).isEqualTo(first);
    }

    @Test
    void metadata_matchesSpec_andVectorIdIsTicketPrefixed() {
        service(800).replaceTicket(7L, "螢幕無法顯示", "NETWORK", "開機後黑屏", "已更換排線");

        List<Document> documents = capturedAdd();
        assertThat(documents).singleElement().satisfies(document -> {
            assertThat(document.getId()).isEqualTo("TICKET-7-0");
            assertThat(document.getMetadata())
                    .containsEntry("sourceType", "TICKET")
                    .containsEntry("sourceId", 7L)
                    .containsEntry("title", "螢幕無法顯示")
                    .containsEntry("category", "NETWORK")
                    .containsEntry("chunkIndex", 0);
        });
    }

    /** category 為 null 時省略，不放進 metadata。 */
    @Test
    void categoryIsOmitted_whenNull() {
        service(800).replaceTicket(7L, "標題", null, "描述", null);

        assertThat(capturedAdd()).singleElement()
                .satisfies(document -> assertThat(document.getMetadata()).doesNotContainKey("category"));
    }

    /** 空白字串的分類視為沒有分類，metadata 省略 category。 */
    @Test
    void blankCategory_isOmittedFromMetadata() {
        service(800).replaceTicket(7L, "標題", "   ", "描述", null);

        assertThat(capturedAdd()).singleElement()
                .satisfies(document -> assertThat(document.getMetadata()).doesNotContainKey("category"));
    }

    /** 描述為空白字串時，內容組合與 null 相同：只剩解法段。 */
    @Test
    void blankDescription_behavesLikeNull_keepsOnlyResolution() {
        service(800).replaceTicket(7L, "標題", null, "   ", "已更換排線");

        assertThat(capturedAdd()).singleElement()
                .satisfies(document -> assertThat(document.getText()).isEqualTo("解法：已更換排線"));
    }

    /** 解法為空白字串時，內容組合與 null 相同：只剩描述。 */
    @Test
    void blankResolution_behavesLikeNull_keepsOnlyDescription() {
        service(800).replaceTicket(7L, "標題", null, "開機後黑屏", "	 ");

        assertThat(capturedAdd()).singleElement()
                .satisfies(document -> assertThat(document.getText()).isEqualTo("開機後黑屏"));
    }

    /** 描述與解法皆為空白字串：與皆為 null 相同，只刪除。 */
    @Test
    void bothBlank_behavesLikeNull_onlyDeletes() {
        service(800).replaceTicket(7L, "標題", null, "  ", "	");

        verify(vectorStore).delete(ticketFilter(7L));
        verify(vectorStore, never()).add(anyList());
    }

    /** 內容為描述加換行與「解法：」段；儲存的內容不含標題行。 */
    @Test
    void content_isDescriptionThenResolution_withoutTitleLine() {
        service(800).replaceTicket(7L, "螢幕無法顯示", "NETWORK", "開機後黑屏", "已更換排線");

        assertThat(capturedAdd()).singleElement().satisfies(document -> {
            assertThat(document.getText()).isEqualTo("開機後黑屏\n解法：已更換排線");
            assertThat(document.getText()).doesNotContain("標題：");
        });
    }

    @Test
    void resolutionNull_omitsResolutionSegment() {
        service(800).replaceTicket(7L, "標題", null, "開機後黑屏", null);

        assertThat(capturedAdd()).singleElement()
                .satisfies(document -> assertThat(document.getText()).isEqualTo("開機後黑屏"));
    }

    @Test
    void descriptionNull_keepsOnlyResolution() {
        service(800).replaceTicket(7L, "標題", null, null, "已更換排線");

        assertThat(capturedAdd()).singleElement()
                .satisfies(document -> assertThat(document.getText()).isEqualTo("解法：已更換排線"));
    }

    /** 描述與解法皆為空：不寫入任何段落，只刪除既有向量。 */
    @Test
    void bothNull_onlyDeletes() {
        service(800).replaceTicket(7L, "標題", null, null, null);

        verify(vectorStore).delete(ticketFilter(7L));
        verify(vectorStore, never()).add(anyList());
    }

    /** 內容較長時切成多段，chunkIndex 從 0 起算、向量 id 各自不同。 */
    @Test
    void longContent_isSplitWithChunkIndexFromZero() {
        String longDescription = "網路中斷與無法連線的狀況重複發生。".repeat(200);

        service(50).replaceTicket(7L, "標題", null, longDescription, "重新啟動路由器");

        List<Document> documents = capturedAdd();
        assertThat(documents).hasSizeGreaterThan(1);
        for (int i = 0; i < documents.size(); i++) {
            assertThat(documents.get(i).getId()).isEqualTo("TICKET-7-" + i);
            assertThat(documents.get(i).getMetadata()).containsEntry("chunkIndex", i);
        }
    }

    @Test
    void deleteFailure_propagatesForRetry() {
        doThrow(new VectorStoreException("chroma down", new RuntimeException()))
                .when(vectorStore).delete(ticketFilter(7L));

        assertThatThrownBy(() -> service(800).replaceTicket(7L, "標題", null, "描述", null))
                .isInstanceOf(VectorStoreException.class);
        verify(vectorStore, never()).add(anyList());
    }

    @Test
    void embeddingFailure_propagatesForRetry() {
        doThrow(new EmbeddingException("embedding 失敗", new RuntimeException()))
                .when(vectorStore).add(anyList());

        assertThatThrownBy(() -> service(800).replaceTicket(7L, "標題", null, "描述", null))
                .isInstanceOf(EmbeddingException.class);
    }
}

package com.smartticket.kb.ticket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.kb.messaging.PoisonMessageException;
import com.smartticket.kb.rag.EmbeddingException;
import com.smartticket.kb.rag.TicketIndexService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** 「工單已結案」訊息的解析與毒訊息判定（architecture.md 5.1、9.6）。索引服務以假物件取代。 */
@ExtendWith(OutputCaptureExtension.class)
class TicketClosedHandlerTest {

    private static final String EVENT_ID = "5e6f7a8b-1111-4222-8333-444455556677";

    private final TicketIndexService indexService = mock(TicketIndexService.class);
    private final TicketClosedHandler handler = new TicketClosedHandler(new ObjectMapper(), indexService);

    private void handle(String json) {
        handler.handle(json.getBytes(StandardCharsets.UTF_8), null);
    }

    @Test
    void validMessage_indexesTicketWithAllFields() {
        handle("""
                {"eventId":"%s","ticketId":42,"title":"螢幕無法顯示","description":"開機後黑屏",
                 "category":"NETWORK","priority":"P2","resolution":"已更換排線",
                 "closedAt":"2026-12-08T10:00:00","requestId":"req-1"}
                """.formatted(EVENT_ID));

        verify(indexService).replaceTicket(42L, "螢幕無法顯示", "NETWORK", "開機後黑屏", "已更換排線");
    }

    /** 未知欄位忽略，不影響處理。 */
    @Test
    void unknownFields_areIgnored() {
        handle("""
                {"eventId":"%s","ticketId":42,"title":"標題","futureField":{"x":[1,2]},"status":"CLOSED"}
                """.formatted(EVENT_ID));

        verify(indexService).replaceTicket(42L, "標題", null, null, null);
    }

    /** description、category、resolution 缺漏或 null 都視為沒有值。 */
    @Test
    void nullableFields_mayBeNullOrMissing() {
        handle("""
                {"eventId":"%s","ticketId":7,"title":"標題","description":null,"category":null,"resolution":null}
                """.formatted(EVENT_ID));

        verify(indexService).replaceTicket(7L, "標題", null, null, null);
    }

    /** description、category、resolution 為空白字串時視為沒有值（與 null 相同）。 */
    @Test
    void blankNullableFields_areTreatedAsAbsent() {
        handle("""
                {"eventId":"%s","ticketId":42,"title":"標題","description":"   ",
                 "category":"  ","resolution":"\\t"}
                """.formatted(EVENT_ID));

        verify(indexService).replaceTicket(42L, "標題", null, null, null);
    }

    /**
     * 實際行為（現行判斷，未改變）：title 只檢查是否為字串，空白字串會通過並原樣寫入。
     * 本測試記錄此行為，若日後要改為毒訊息，需同時修改此測試。
     */
    @Test
    void blankTitle_isAcceptedAsIs_currentBehavior() {
        handle("""
                {"eventId":"%s","ticketId":42,"title":"   "}
                """.formatted(EVENT_ID));

        verify(indexService).replaceTicket(42L, "   ", null, null, null);
    }

    /** 解析後的訊息 toString 只輸出 eventId 與 ticketId，不含標題、描述、分類或解法。 */
    @Test
    void parsedMessage_toStringOmitsTicketContent() {
        TicketClosedHandler.Message message = new TicketClosedHandler.Message(EVENT_ID, 42L,
                "秘密標題", "秘密描述", "秘密分類", "秘密解法");

        assertThat(message.toString())
                .contains(EVENT_ID)
                .contains("ticketId=42")
                .doesNotContain("秘密標題")
                .doesNotContain("秘密描述")
                .doesNotContain("秘密分類")
                .doesNotContain("秘密解法");
    }

    @Test
    void headerRequestId_isUsedWhenValid_andIgnoredWhenInvalid() {
        handler.handle(("{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":1,\"title\":\"t\"}")
                .getBytes(StandardCharsets.UTF_8), "bad id with spaces");

        verify(indexService).replaceTicket(eq(1L), eq("t"), any(), any(), any());
    }

    @ParameterizedTest(name = "poison: {0}")
    @ValueSource(strings = {
            // 內容為空或格式錯誤
            "",
            "not json",
            "[1,2,3]",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":1,\"title\":\"t\"} trailing",
            // eventId 缺漏或不是 UUID
            "{\"ticketId\":1,\"title\":\"t\"}",
            "{\"eventId\":\"not-a-uuid\",\"ticketId\":1,\"title\":\"t\"}",
            "{\"eventId\":12,\"ticketId\":1,\"title\":\"t\"}",
            // ticketId 缺漏或非整數
            "{\"eventId\":\"" + EVENT_ID + "\",\"title\":\"t\"}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":\"1\",\"title\":\"t\"}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":1.5,\"title\":\"t\"}",
            // title 缺漏、null 或非字串
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":1}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":1,\"title\":null}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":1,\"title\":7}",
            // 其他可為 null 的欄位若型別不符
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":1,\"title\":\"t\",\"description\":5}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":1,\"title\":\"t\",\"category\":{}}",
            "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":1,\"title\":\"t\",\"resolution\":true}"
    })
    void poisonMessage_isRejectedWithoutCallingIndexService(String json) {
        assertThatThrownBy(() -> handle(json)).isInstanceOf(PoisonMessageException.class);

        verifyNoInteractions(indexService);
    }

    /** 嵌入或向量庫失敗不是毒訊息：原樣丟出，交給重試。 */
    @Test
    void indexFailure_isRethrownForRetry_notPoison() {
        doThrow(new EmbeddingException("embedding 失敗", new RuntimeException("x")))
                .when(indexService).replaceTicket(anyLong(), anyString(), any(), any(), any());

        assertThatThrownBy(() -> handle("{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":3,\"title\":\"t\"}"))
                .isInstanceOf(EmbeddingException.class)
                .isNotInstanceOf(PoisonMessageException.class);
    }

    /** log 只記工單 id、事件 id 與失敗類型，不記標題、描述或解法原文。 */
    @Test
    void logs_doNotContainTicketContent(CapturedOutput output) {
        doThrow(new EmbeddingException("embedding 失敗", new RuntimeException("秘密原文")))
                .when(indexService).replaceTicket(anyLong(), anyString(), any(), any(), any());

        assertThatThrownBy(() -> handle("{\"eventId\":\"" + EVENT_ID
                + "\",\"ticketId\":3,\"title\":\"秘密標題\",\"description\":\"秘密描述\",\"resolution\":\"秘密解法\"}"))
                .isInstanceOf(EmbeddingException.class);

        assertThat(output.getAll()).contains("ticketId=3").contains("EmbeddingException")
                .doesNotContain("秘密標題").doesNotContain("秘密描述").doesNotContain("秘密解法")
                .doesNotContain("秘密原文");
    }

    private static long anyLong() {
        return org.mockito.ArgumentMatchers.anyLong();
    }
}

package com.smartticket.ticket.jev;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.ticket.messaging.PoisonMessageException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.transaction.CannotCreateTransactionException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 「Jev 判斷結果」訊息的解析、毒訊息判定與 request id（architecture.md 4.2、5.2）。 */
class JevResultHandlerTest {

    private static final String EVENT_ID = "0b0c7a3e-1111-4222-8333-444455556666";
    private static final String VALID = "{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":7,"
            + "\"needsEscalation\":true,\"securityIncident\":false,"
            + "\"difficultyScore\":3.5,\"urgencyScore\":4,\"impactScore\":2.25}";

    private final JevResultService resultService = mock(JevResultService.class);
    private final JevResultHandler handler = new JevResultHandler(new ObjectMapper(), resultService);

    private ListAppender<ILoggingEvent> logAppender;
    private Logger handlerLogger;

    @BeforeEach
    void setUp() {
        handlerLogger = (Logger) LoggerFactory.getLogger(JevResultHandler.class);
        logAppender = new ListAppender<>() {
            @Override
            protected void append(ILoggingEvent event) {
                // 記錄當下就取出 MDC：處理結束後 MDC 已清掉
                event.prepareForDeferredProcessing();
                super.append(event);
            }
        };
        logAppender.start();
        handlerLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        handlerLogger.detachAppender(logAppender);
        MDC.clear();
    }

    // ---- 解析 ----

    @Test
    void validMessage_isParsedAndPassedToService() {
        handler.handle(json(VALID), "req-1");

        JevResultMessage message = passed();
        assertThat(message.eventId()).isEqualTo(EVENT_ID);
        assertThat(message.ticketId()).isEqualTo(7L);
        assertThat(message.needsEscalation()).isTrue();
        assertThat(message.securityIncident()).isFalse();
        assertThat(message.difficultyScore()).isEqualByComparingTo("3.5");
        assertThat(message.urgencyScore()).isEqualByComparingTo("4");
        assertThat(message.impactScore()).isEqualByComparingTo("2.25");
    }

    /** 判斷失敗的項目為 null，缺漏的欄位視同 null（未判斷）。 */
    @Test
    void nullOrMissingItems_areNull() {
        handler.handle(json("{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":7,"
                + "\"needsEscalation\":null,\"difficultyScore\":null}"), null);

        JevResultMessage message = passed();
        assertThat(message.needsEscalation()).isNull();
        assertThat(message.securityIncident()).isNull();
        assertThat(message.difficultyScore()).isNull();
        assertThat(message.urgencyScore()).isNull();
        assertThat(message.impactScore()).isNull();
    }

    @Test
    void unknownFields_areIgnored() {
        handler.handle(json(VALID.replace("}", ",\"futureField\":\"x\",\"nested\":{\"a\":[1]}}")), null);

        assertThat(passed().ticketId()).isEqualTo(7L);
    }

    /** 小數以原值讀入（不經 double），邊界的範圍檢查才不會失準；範圍由 Service 檢查，這裡不擋。 */
    @Test
    void decimals_areReadExactly_withoutRangeCheck() {
        handler.handle(json("{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":7,"
                + "\"difficultyScore\":5.0000000000000000001,\"urgencyScore\":0.99999999999999999999,"
                + "\"impactScore\":-12.5}"), null);

        JevResultMessage message = passed();
        assertThat(message.difficultyScore()).isEqualByComparingTo("5.0000000000000000001");
        assertThat(message.urgencyScore()).isEqualByComparingTo("0.99999999999999999999");
        assertThat(message.impactScore()).isEqualByComparingTo("-12.5");
    }

    @Test
    void largeIntegralTicketId_withinLongRange_isAccepted() {
        handler.handle(json("{\"eventId\":\"" + EVENT_ID + "\",\"ticketId\":9223372036854775807}"), null);

        assertThat(passed().ticketId()).isEqualTo(Long.MAX_VALUE);
    }

    // ---- 毒訊息 ----

    /** 不重試，直接進死信佇列；"E" 代表合法的 eventId。 */
    @ParameterizedTest
    @ValueSource(strings = {
            // 不是 JSON 物件
            "not json",
            "{\"eventId\":",
            "[]",
            "null",
            "\"text\"",
            "123",
            "   ",
            "{\"eventId\":\"E\",\"ticketId\":7} trailing",
            "{\"eventId\":\"E\",\"ticketId\":7}{}",
            // eventId 缺少或不是 UUID
            "{}",
            "{\"ticketId\":7}",
            "{\"eventId\":null,\"ticketId\":7}",
            "{\"eventId\":\"\",\"ticketId\":7}",
            "{\"eventId\":\"not-a-uuid\",\"ticketId\":7}",
            "{\"eventId\":\"1-1-1-1-1\",\"ticketId\":7}",
            "{\"eventId\":123,\"ticketId\":7}",
            "{\"eventId\":[\"E\"],\"ticketId\":7}",
            // ticketId 缺少或不是整數
            "{\"eventId\":\"E\"}",
            "{\"eventId\":\"E\",\"ticketId\":null}",
            "{\"eventId\":\"E\",\"ticketId\":\"7\"}",
            "{\"eventId\":\"E\",\"ticketId\":7.5}",
            "{\"eventId\":\"E\",\"ticketId\":7.0}",
            "{\"eventId\":\"E\",\"ticketId\":1e2}",
            "{\"eventId\":\"E\",\"ticketId\":9223372036854775808}",
            "{\"eventId\":\"E\",\"ticketId\":true}",
            "{\"eventId\":\"E\",\"ticketId\":{\"id\":7}}",
            // 布林欄位型別不符（不接受字串或數字）
            "{\"eventId\":\"E\",\"ticketId\":7,\"needsEscalation\":\"true\"}",
            "{\"eventId\":\"E\",\"ticketId\":7,\"securityIncident\":\"false\"}",
            "{\"eventId\":\"E\",\"ticketId\":7,\"needsEscalation\":1}",
            "{\"eventId\":\"E\",\"ticketId\":7,\"securityIncident\":0}",
            "{\"eventId\":\"E\",\"ticketId\":7,\"needsEscalation\":{}}",
            // 分數型別不符（不接受字串、布林、陣列、物件）
            "{\"eventId\":\"E\",\"ticketId\":7,\"difficultyScore\":\"3.5\"}",
            "{\"eventId\":\"E\",\"ticketId\":7,\"urgencyScore\":\"4\"}",
            "{\"eventId\":\"E\",\"ticketId\":7,\"impactScore\":true}",
            "{\"eventId\":\"E\",\"ticketId\":7,\"impactScore\":[3]}",
            "{\"eventId\":\"E\",\"ticketId\":7,\"difficultyScore\":{\"value\":3}}",
            "{\"eventId\":\"E\",\"ticketId\":7,\"difficultyScore\":NaN}"
    })
    void poisonMessage_isRejected_withoutCallingService(String body) {
        assertThatThrownBy(() -> handler.handle(json(body.replace("\"E\"", "\"" + EVENT_ID + "\"")), "req-1"))
                .isInstanceOf(PoisonMessageException.class);

        verify(resultService, never()).apply(any());
    }

    @Test
    void emptyBody_isPoison() {
        assertThatThrownBy(() -> handler.handle(new byte[0], null)).isInstanceOf(PoisonMessageException.class);
        assertThatThrownBy(() -> handler.handle(null, null)).isInstanceOf(PoisonMessageException.class);

        verify(resultService, never()).apply(any());
    }

    /** 例外訊息與 log 只含本系統自訂的文字，不帶訊息原文。 */
    @Test
    void poisonMessage_doesNotEchoBody_inExceptionOrLog() {
        String body = "{\"title\":\"機密標題 secret-title\",\"description\":\"secret-description\","
                + "\"eventId\":\"secret-event\",\"ticketId\":7}";

        assertThatThrownBy(() -> handler.handle(json(body), "req-poison"))
                .isInstanceOf(PoisonMessageException.class)
                .hasMessageNotContaining("secret");

        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.WARN);
            assertThat(entry.getFormattedMessage()).contains("不重試").doesNotContain("secret", "機密標題");
            assertThat(entry.getMDCPropertyMap()).containsEntry("requestId", "req-poison");
        });
    }

    // ---- 其他失敗：交給重試 ----

    @Test
    void serviceFailure_isRethrownAsIs_andLoggedWithTypeOnly() {
        CannotCreateTransactionException failure =
                new CannotCreateTransactionException("jdbc:mysql://db password=hunter2");
        doThrow(failure).when(resultService).apply(any());

        assertThatThrownBy(() -> handler.handle(json(VALID), "req-db")).isSameAs(failure);

        assertThat(logAppender.list).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.WARN);
            assertThat(entry.getFormattedMessage())
                    .contains("ticketId=7", "eventId=" + EVENT_ID, "CannotCreateTransactionException")
                    .doesNotContain("hunter2", "jdbc:mysql");
            assertThat(entry.getThrowableProxy()).isNull();
            assertThat(entry.getMDCPropertyMap()).containsEntry("requestId", "req-db");
        });
    }

    // ---- request id ----

    @Test
    void validHeaderRequestId_isInMdcWhileProcessing_andCleared() {
        List<String> seen = captureMdcDuringProcessing();

        handler.handle(json(VALID), "req-abc_1");

        assertThat(seen).containsExactly("req-abc_1");
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void maxLengthHeaderRequestId_isAccepted() {
        List<String> seen = captureMdcDuringProcessing();

        handler.handle(json(VALID), "a".repeat(64));

        assertThat(seen).containsExactly("a".repeat(64));
    }

    /** 沒帶或不合法：丟棄原值，產生新的 id。 */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "has space", "bad\nforged", "semi;colon", "中文",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    void missingOrInvalidHeaderRequestId_isReplacedByNewId(String header) {
        List<String> seen = captureMdcDuringProcessing();

        handler.handle(json(VALID), header);

        assertThat(seen).singleElement().satisfies(id -> {
            assertThat(UUID.fromString(id)).isNotNull();
            assertThat(id).isNotEqualTo(header);
        });
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void mdcIsCleared_afterPoisonMessage_andAfterFailure() {
        assertThatThrownBy(() -> handler.handle(json("not json"), "req-1"))
                .isInstanceOf(PoisonMessageException.class);
        assertThat(MDC.get("requestId")).isNull();

        doThrow(new IllegalStateException("db down")).when(resultService).apply(any());
        assertThatThrownBy(() -> handler.handle(json(VALID), "req-2")).isInstanceOf(IllegalStateException.class);
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void requestIdOfPreviousMessage_doesNotLeak() {
        handler.handle(json(VALID), "req-a");
        List<String> seen = captureMdcDuringProcessing();

        handler.handle(json(VALID), null);

        assertThat(seen).singleElement().satisfies(id -> assertThat(id).isNotEqualTo("req-a"));
    }

    // ---- 輔助方法 ----

    private static byte[] json(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private JevResultMessage passed() {
        ArgumentCaptor<JevResultMessage> captor = ArgumentCaptor.forClass(JevResultMessage.class);
        verify(resultService).apply(captor.capture());
        return captor.getValue();
    }

    private List<String> captureMdcDuringProcessing() {
        List<String> seen = new ArrayList<>();
        doAnswer(invocation -> {
            seen.add(MDC.get("requestId"));
            return true;
        }).when(resultService).apply(any());
        return seen;
    }
}

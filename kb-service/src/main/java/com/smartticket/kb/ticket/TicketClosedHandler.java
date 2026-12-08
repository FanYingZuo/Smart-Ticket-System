package com.smartticket.kb.ticket;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.smartticket.kb.messaging.MessageIds;
import com.smartticket.kb.messaging.PoisonMessageException;
import com.smartticket.kb.rag.TicketIndexService;
import com.smartticket.kb.web.RequestIdValve;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.UUID;

/**
 * 處理一則「工單已結案」訊息：解析並檢查型別，交給 {@link TicketIndexService} 寫入檢索副本。
 * <ul>
 *   <li>毒訊息丟出 {@link PoisonMessageException}，不重試，直接進死信佇列：內容為空、不是 JSON 物件、
 *       eventId 缺少或不是 UUID、ticketId 不是整數、title 缺少或不是字串，或其他欄位的 JSON 型別不符。
 *       description、category、resolution 缺漏或 null 視為沒有值。未知欄位忽略。</li>
 *   <li>寫入失敗（embedding、Chroma 等）原樣丟出，由消費端重試，用完後進死信佇列。</li>
 *   <li>log 只記工單 id、事件 id 與失敗類型，不記標題、描述或解法（architecture.md 5.1、4.2）。</li>
 * </ul>
 */
@Service
public class TicketClosedHandler {

    private static final Logger LOG = LoggerFactory.getLogger(TicketClosedHandler.class);

    private final ObjectReader reader;
    private final TicketIndexService indexService;

    public TicketClosedHandler(ObjectMapper objectMapper, TicketIndexService indexService) {
        this.reader = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.indexService = indexService;
    }

    /**
     * @param body            訊息內容（JSON）
     * @param headerRequestId 訊息 header 的 X-Request-Id，可為 null
     * @throws PoisonMessageException 訊息無法處理，重試不會改變結果
     */
    public void handle(byte[] body, String headerRequestId) {
        String requestId = MessageIds.validOrNull(headerRequestId);
        MDC.put(RequestIdValve.MDC_KEY, requestId != null ? requestId : UUID.randomUUID().toString());
        try {
            Message message;
            try {
                message = parse(body);
            } catch (PoisonMessageException ex) {
                LOG.warn("工單結案訊息無法處理，不重試，移入死信佇列：{}", ex.getMessage());
                throw ex;
            }
            try {
                indexService.replaceTicket(message.ticketId(), message.title(), message.category(),
                        message.description(), message.resolution());
            } catch (RuntimeException ex) {
                // 只記例外類型：例外原文可能夾帶內容或連線資訊
                LOG.warn("工單結案索引寫入失敗，依重試策略處理：ticketId={} eventId={} 例外類型={}",
                        message.ticketId(), message.eventId(), ex.getClass().getSimpleName());
                throw ex;
            }
        } finally {
            MDC.remove(RequestIdValve.MDC_KEY);
        }
    }

    /** 解析後的訊息。toString 只輸出 eventId 與 ticketId，避免整個物件被寫進 log。 */
    record Message(String eventId, Long ticketId, String title, String description, String category,
                   String resolution) {

        @Override
        public String toString() {
            return "Message[eventId=" + eventId + ", ticketId=" + ticketId + "]";
        }
    }

    private Message parse(byte[] body) {
        if (body == null || body.length == 0) {
            throw new PoisonMessageException("訊息內容為空");
        }
        JsonNode root;
        try {
            root = reader.readTree(body);
        } catch (IOException ex) {
            // 不帶原始例外：Jackson 的訊息會引用部分原文
            throw new PoisonMessageException("訊息不是合法的 JSON");
        }
        if (root == null || !root.isObject()) {
            throw new PoisonMessageException("訊息不是 JSON 物件");
        }
        return new Message(
                eventId(root.get("eventId")),
                ticketId(root.get("ticketId")),
                requiredText(root, "title"),
                optionalText(root, "description"),
                optionalText(root, "category"),
                optionalText(root, "resolution"));
    }

    private static String eventId(JsonNode node) {
        if (node == null || node.isNull()) {
            throw new PoisonMessageException("訊息缺少 eventId");
        }
        if (!node.isTextual() || !isUuid(node.textValue())) {
            throw new PoisonMessageException("訊息的 eventId 不是合法的 UUID");
        }
        return node.textValue();
    }

    private static Long ticketId(JsonNode node) {
        if (node == null || node.isNull()) {
            throw new PoisonMessageException("訊息缺少 ticketId");
        }
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new PoisonMessageException("訊息的 ticketId 不是整數");
        }
        return node.longValue();
    }

    private static String requiredText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            throw new PoisonMessageException("訊息缺少 " + field);
        }
        if (!node.isTextual()) {
            throw new PoisonMessageException("訊息的 " + field + " 不是字串");
        }
        return node.textValue();
    }

    /** 缺漏、null 或空白字串回傳 null（視為沒有值）；其他非字串為型別不符。 */
    private static String optionalText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new PoisonMessageException("訊息的 " + field + " 不是字串");
        }
        return node.textValue().isBlank() ? null : node.textValue();
    }

    private static boolean isUuid(String value) {
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}

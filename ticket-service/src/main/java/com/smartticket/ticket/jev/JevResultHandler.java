package com.smartticket.ticket.jev;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.smartticket.ticket.messaging.MessageIds;
import com.smartticket.ticket.messaging.PoisonMessageException;
import com.smartticket.ticket.web.RequestIdValve;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * 處理一則「Jev 判斷結果」訊息：決定 request id、解析並檢查型別，交給 {@link JevResultService} 寫入。
 * <ul>
 *   <li>request id 取訊息 header {@code X-Request-Id}：合法就沿用，沒有或不合法就產生新的。處理期間放進 MDC，
 *       使這則訊息的每一行 log 都帶同一個 id（architecture.md 4.2），結束時一定清掉。</li>
 *   <li>毒訊息丟出 {@link PoisonMessageException}，不重試，直接進死信佇列：內容為空、不是 JSON 物件、
 *       eventId 缺少或不是 UUID、ticketId 缺少，或欄位的 JSON 型別不符。欄位缺漏視同 null。</li>
 *   <li>型別一律依 JSON 原生型別判斷，不做轉型：{@code "true"}、{@code "3.5"} 這類字串、以數字表示的布林值、
 *       有小數的 ticketId 都是型別不符。未知欄位忽略。</li>
 *   <li>其他失敗（例如資料庫錯誤）原樣丟出，由消費端的重試策略處理，用完後進死信佇列。</li>
 *   <li>log 只記工單 id、事件 id 與失敗類型，不記訊息原文（architecture.md 5.2 日誌）。</li>
 * </ul>
 */
@Service
public class JevResultHandler {

    private static final Logger LOG = LoggerFactory.getLogger(JevResultHandler.class);

    private final ObjectReader reader;
    private final JevResultService resultService;

    public JevResultHandler(ObjectMapper objectMapper, JevResultService resultService) {
        // 小數以 BigDecimal 讀入，保留原值供範圍檢查；JSON 後面另有內容也視為不合法
        this.reader = objectMapper.reader()
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.resultService = resultService;
    }

    /**
     * @param body            訊息內容（JSON）
     * @param headerRequestId 訊息 header 的 X-Request-Id，可為 null
     * @throws PoisonMessageException 訊息無法處理，重試不會改變結果
     */
    public void handle(byte[] body, String headerRequestId) {
        String requestId = MessageIds.validOrNull(headerRequestId);
        // 不合法的原始值直接丟棄，不寫入 log
        MDC.put(RequestIdValve.MDC_KEY, requestId != null ? requestId : UUID.randomUUID().toString());
        try {
            JevResultMessage message;
            try {
                message = parse(body);
            } catch (PoisonMessageException ex) {
                LOG.warn("Jev 判斷結果訊息無法處理，不重試，移入死信佇列：{}", ex.getMessage());
                throw ex;
            }
            try {
                resultService.apply(message);
            } catch (RuntimeException ex) {
                // 只記例外類型：例外原文（例如資料庫錯誤）可能夾帶欄位值或連線資訊（architecture.md 4.2）
                LOG.warn("Jev 判斷結果寫入失敗，依重試策略處理：ticketId={} eventId={} 例外類型={}",
                        message.ticketId(), message.eventId(), ex.getClass().getSimpleName());
                throw ex;
            }
        } finally {
            // 執行緒會重用，離開前一定要清掉
            MDC.remove(RequestIdValve.MDC_KEY);
        }
    }

    private JevResultMessage parse(byte[] body) {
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
        return new JevResultMessage(
                eventId(root.get("eventId")),
                ticketId(root.get("ticketId")),
                optionalBoolean(root, "needsEscalation"),
                optionalBoolean(root, "securityIncident"),
                optionalScore(root, "difficultyScore"),
                optionalScore(root, "urgencyScore"),
                optionalScore(root, "impactScore"));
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

    private static long ticketId(JsonNode node) {
        if (node == null || node.isNull()) {
            throw new PoisonMessageException("訊息缺少 ticketId");
        }
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new PoisonMessageException("訊息的 ticketId 不是整數");
        }
        return node.longValue();
    }

    /** 缺漏或 null 回傳 null（未判斷）；其他非布林值為型別不符。 */
    private static Boolean optionalBoolean(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isBoolean()) {
            throw new PoisonMessageException("訊息的 " + field + " 不是布林值");
        }
        return node.booleanValue();
    }

    /** 缺漏或 null 回傳 null（未判斷）；其他非數字為型別不符。範圍不在這裡檢查。 */
    private static BigDecimal optionalScore(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isNumber()) {
            throw new PoisonMessageException("訊息的 " + field + " 不是數字");
        }
        return node.decimalValue();
    }

    private static boolean isUuid(String value) {
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}

package com.smartticket.aiassist.jev;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.smartticket.aiassist.messaging.MessageIds;
import com.smartticket.aiassist.messaging.PoisonMessageException;
import com.smartticket.aiassist.web.RequestIdValve;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

/**
 * 處理一則「工單已建立」訊息：解析並檢查型別，判斷（{@link JevAssessmentService}），發布「Jev 判斷結果」。
 * <ul>
 *   <li>request id 取 header {@code X-Request-Id}，格式合法就沿用；沒有就取事件內的 requestId；都沒有則不帶此 header。
 *       處理期間放進 MDC，結束時一定清掉（architecture.md 4.2）。</li>
 *   <li>毒訊息丟出 {@link PoisonMessageException}，不重試，直接進死信佇列：內容為空、不是 JSON 物件、
 *       eventId 缺少或不是 UUID、ticketId 不是整數、title 缺少，或欄位的 JSON 型別不符。
 *       description、priority、category、requestId 缺漏或 null 視為沒有值。未知欄位忽略。</li>
 *   <li>Jev 失敗不丟例外：{@link JevAssessmentService} 把該項改為 null，結果照常發布。</li>
 *   <li>發布失敗原樣丟出，由消費端的重試策略處理（重試會再呼叫一次 Jev）。</li>
 *   <li>log 只記工單 id、事件 id 與失敗類型，不記 title、description 與 Jev 回傳原文（architecture.md 4.2、5.2）。</li>
 * </ul>
 */
@Service
public class TicketCreatedHandler {

    private static final Logger LOG = LoggerFactory.getLogger(TicketCreatedHandler.class);

    private final ObjectReader reader;
    private final JevAssessmentService assessmentService;
    private final JevResultPublisher publisher;

    public TicketCreatedHandler(ObjectMapper objectMapper, JevAssessmentService assessmentService,
                                JevResultPublisher publisher) {
        // 小數不會出現在本事件；FAIL_ON_TRAILING_TOKENS 讓 JSON 後面多出內容的訊息也視為不合法
        this.reader = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.assessmentService = assessmentService;
        this.publisher = publisher;
    }

    /**
     * @param body            訊息內容（JSON）
     * @param headerRequestId 訊息 header 的 X-Request-Id，可為 null
     * @throws PoisonMessageException 訊息無法處理，重試不會改變結果
     */
    public void handle(byte[] body, String headerRequestId) {
        String headerId = MessageIds.validOrNull(headerRequestId);
        // 不合法的原始值直接丟棄，不寫入 log；沒有合法值時 log 用新的 id，但不帶到結果訊息
        MDC.put(RequestIdValve.MDC_KEY, headerId != null ? headerId : UUID.randomUUID().toString());
        try {
            TicketCreatedMessage message;
            try {
                message = parse(body);
            } catch (PoisonMessageException ex) {
                LOG.warn("工單已建立訊息無法處理，不重試，移入死信佇列：{}", ex.getMessage());
                throw ex;
            }
            String requestId = headerId != null ? headerId : MessageIds.validOrNull(message.requestId());
            if (headerId == null && requestId != null) {
                MDC.put(RequestIdValve.MDC_KEY, requestId);
            }

            JevAssessment assessment = assessmentService.assess(message);
            JevResultMessage result = new JevResultMessage(
                    UUID.randomUUID().toString(),
                    message.ticketId(),
                    assessment.needsEscalation(),
                    assessment.securityIncident(),
                    assessment.difficultyScore(),
                    assessment.urgencyScore(),
                    assessment.impactScore());
            try {
                publisher.publish(result, requestId);
            } catch (RuntimeException ex) {
                // 只記例外類型：例外原文可能夾帶連線資訊（architecture.md 4.2）
                LOG.warn("Jev 判斷結果發布失敗，依重試策略處理：ticketId={} eventId={} 例外類型={}",
                        message.ticketId(), message.eventId(), ex.getClass().getSimpleName());
                throw ex;
            }
        } finally {
            // 執行緒會重用，離開前一定要清掉
            MDC.remove(RequestIdValve.MDC_KEY);
        }
    }

    private TicketCreatedMessage parse(byte[] body) {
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
        return new TicketCreatedMessage(
                eventId(root.get("eventId")),
                ticketId(root.get("ticketId")),
                requiredText(root, "title"),
                optionalText(root, "description"),
                optionalText(root, "priority"),
                optionalText(root, "category"),
                optionalText(root, "requestId"));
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

    /** 缺漏或 null 回傳 null；其他非字串為型別不符。 */
    private static String optionalText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new PoisonMessageException("訊息的 " + field + " 不是字串");
        }
        return node.textValue();
    }

    private static boolean isUuid(String value) {
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}

package com.smartticket.notification.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.notification.event.TicketStatusChangedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 處理一則工單狀態轉移訊息：解析、驗證、寫入通知歷程。
 * <ul>
 *   <li>處理期間把 request id 放進 MDC，使這則訊息的每一行 log 都帶同一個 id（architecture.md 4.2）。
 *       以事件內的 requestId 為準，其次是訊息 header；兩者都沒有或不合法時產生新的 id。</li>
 *   <li>訊息無法解析或缺少必要欄位丟出 {@link PoisonMessageException}（不重試）；
 *       其他失敗（例如資料庫暫時無法使用）原樣丟出，由消費端的重試策略處理。</li>
 * </ul>
 */
@Service
public class TicketEventHandler {

    public static final String MDC_KEY = "requestId";

    private static final Logger LOG = LoggerFactory.getLogger(TicketEventHandler.class);
    /** 與各服務相同的合法值：1–64 個字元，只允許英數字、-、_ */
    private static final Pattern VALID_REQUEST_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final int MAX_STATUS_LENGTH = 20;
    private static final int MAX_CHANGED_BY_LENGTH = 255;

    private final ObjectMapper objectMapper;
    private final NotificationService notificationService;

    public TicketEventHandler(ObjectMapper objectMapper, NotificationService notificationService) {
        this.objectMapper = objectMapper;
        this.notificationService = notificationService;
    }

    /**
     * @param body                訊息內容（JSON）
     * @param headerRequestId     訊息 header 的 X-Request-Id，可為 null
     * @throws PoisonMessageException 訊息無法處理，重試不會改變結果
     */
    public void handle(byte[] body, String headerRequestId) {
        String headerId = validOrNull(headerRequestId);
        if (headerId != null) {
            // 解析失敗時事件內的 id 不可用，先以 header 的 id 讓失敗紀錄也能被查到
            MDC.put(MDC_KEY, headerId);
        }
        try {
            TicketStatusChangedEvent event = parse(body);
            String requestId = validOrNull(event.requestId());
            if (requestId == null) {
                requestId = headerId != null ? headerId : UUID.randomUUID().toString();
            }
            MDC.put(MDC_KEY, requestId);
            notificationService.record(event);
        } catch (PoisonMessageException ex) {
            LOG.warn("訊息無法處理，不重試：{}", ex.getMessage());
            throw ex;
        } catch (RuntimeException ex) {
            // 只記例外類型：例外原文（例如資料庫錯誤）可能夾帶欄位值（architecture.md 4.2）
            LOG.warn("通知事件處理失敗，依重試策略處理：例外類型={}", ex.getClass().getSimpleName());
            throw ex;
        } finally {
            // 執行緒會重用，離開前一定要清掉
            MDC.remove(MDC_KEY);
        }
    }

    private TicketStatusChangedEvent parse(byte[] body) {
        if (body == null || body.length == 0) {
            throw new PoisonMessageException("訊息內容為空");
        }
        TicketStatusChangedEvent event;
        try {
            event = objectMapper.readValue(body, TicketStatusChangedEvent.class);
        } catch (JsonProcessingException ex) {
            // 不帶原始例外：Jackson 的訊息會引用部分原文
            throw new PoisonMessageException("訊息不是合法的事件 JSON");
        } catch (IOException ex) {
            throw new PoisonMessageException("訊息不是合法的事件 JSON");
        }
        if (event == null) {
            throw new PoisonMessageException("訊息不是合法的事件 JSON");
        }
        validate(event);
        return event;
    }

    private static void validate(TicketStatusChangedEvent event) {
        if (event.eventId() == null || !isUuid(event.eventId())) {
            throw new PoisonMessageException("事件缺少合法的 eventId");
        }
        if (event.ticketId() == null) {
            throw new PoisonMessageException("事件缺少 ticketId");
        }
        requireText(event.fromStatus(), MAX_STATUS_LENGTH, "fromStatus");
        requireText(event.toStatus(), MAX_STATUS_LENGTH, "toStatus");
        requireText(event.changedBy(), MAX_CHANGED_BY_LENGTH, "changedBy");
        if (event.changedAt() == null) {
            throw new PoisonMessageException("事件缺少 changedAt");
        }
        // requestId 會寫入資料表與 log，格式不合法就不接受（不寫入未驗證的值）
        if (event.requestId() != null && !VALID_REQUEST_ID.matcher(event.requestId()).matches()) {
            throw new PoisonMessageException("事件的 requestId 格式不合法");
        }
    }

    private static void requireText(String value, int maxLength, String field) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new PoisonMessageException("事件的 " + field + " 缺少或不合法");
        }
    }

    private static boolean isUuid(String value) {
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static String validOrNull(String requestId) {
        return requestId != null && VALID_REQUEST_ID.matcher(requestId).matches() ? requestId : null;
    }
}

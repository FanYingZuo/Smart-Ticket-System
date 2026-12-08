package com.smartticket.dashboard.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartticket.dashboard.config.EventTopology;
import com.smartticket.dashboard.event.TicketEvent;
import com.smartticket.dashboard.event.TicketReassignedEvent;
import com.smartticket.dashboard.event.TicketSnapshot;
import com.smartticket.dashboard.event.TicketStatusChangedEvent;
import com.smartticket.dashboard.messaging.PoisonMessageException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 處理一則工單事件訊息：依 routing key 判斷事件類型，解析、驗證，交給 {@link TicketSlaViewService} 寫入讀取模型。
 * <ul>
 *   <li>處理期間把 request id 放進 MDC（architecture.md 4.2）。</li>
 *   <li>訊息無法解析、型別不符、缺少必要欄位、或 routing key 未知，丟出 {@link PoisonMessageException}（不重試）；
 *       其他失敗（例如資料庫暫時無法使用）原樣丟出，由消費端的重試策略處理。</li>
 * </ul>
 */
@Service
public class TicketEventHandler {

    public static final String MDC_KEY = "requestId";

    private static final Logger LOG = LoggerFactory.getLogger(TicketEventHandler.class);
    /** 與各服務相同的合法值：1–64 個字元，只允許英數字、-、_ */
    private static final Pattern VALID_REQUEST_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Set<String> PRIORITIES = Set.of("P1", "P2", "P3");
    private static final int MAX_STATUS_LENGTH = 20;
    private static final int MAX_TEAM_LENGTH = 255;

    private final ObjectMapper objectMapper;
    private final TicketSlaViewService viewService;

    public TicketEventHandler(ObjectMapper objectMapper, TicketSlaViewService viewService) {
        this.objectMapper = objectMapper;
        this.viewService = viewService;
    }

    /**
     * @param routingKey      訊息的 routing key，決定事件類型
     * @param body            訊息內容（JSON）
     * @param headerRequestId 訊息 header 的 X-Request-Id，可為 null
     * @throws PoisonMessageException 訊息無法處理，重試不會改變結果
     */
    public void handle(String routingKey, byte[] body, String headerRequestId) {
        String headerId = validOrNull(headerRequestId);
        if (headerId != null) {
            // 解析失敗時事件內的 id 不可用，先以 header 的 id 讓失敗紀錄也能被查到
            MDC.put(MDC_KEY, headerId);
        }
        try {
            TicketEvent event = parse(routingKey, body);
            String requestId = validOrNull(event.requestId());
            if (requestId == null) {
                requestId = headerId != null ? headerId : UUID.randomUUID().toString();
            }
            MDC.put(MDC_KEY, requestId);
            viewService.apply(event.eventId(), event.ticketId(), event.ticket());
        } catch (PoisonMessageException ex) {
            LOG.warn("訊息無法處理，不重試：{}", ex.getMessage());
            throw ex;
        } catch (RuntimeException ex) {
            // 只記例外類型：例外原文（例如資料庫錯誤）可能夾帶欄位值（architecture.md 4.2）
            LOG.warn("工單事件處理失敗，依重試策略處理：例外類型={}", ex.getClass().getSimpleName());
            throw ex;
        } finally {
            // 執行緒會重用，離開前一定要清掉
            MDC.remove(MDC_KEY);
        }
    }

    private TicketEvent parse(String routingKey, byte[] body) {
        Class<? extends TicketEvent> type = eventType(routingKey);
        if (body == null || body.length == 0) {
            throw new PoisonMessageException("訊息內容為空");
        }
        TicketEvent event;
        try {
            event = objectMapper.readValue(body, type);
        } catch (IOException ex) {
            // 不帶原始例外：Jackson 的訊息會引用部分原文（含欄位值）
            throw new PoisonMessageException("訊息不是合法的事件 JSON");
        }
        if (event == null) {
            throw new PoisonMessageException("訊息不是合法的事件 JSON");
        }
        validate(event);
        return event;
    }

    private static Class<? extends TicketEvent> eventType(String routingKey) {
        if (EventTopology.STATUS_CHANGED_ROUTING_KEY.equals(routingKey)) {
            return TicketStatusChangedEvent.class;
        }
        if (EventTopology.REASSIGNED_ROUTING_KEY.equals(routingKey)) {
            return TicketReassignedEvent.class;
        }
        throw new PoisonMessageException("未知的事件類型");
    }

    private static void validate(TicketEvent event) {
        if (event.eventId() == null || !isUuid(event.eventId())) {
            throw new PoisonMessageException("事件缺少合法的 eventId");
        }
        if (event.ticketId() == null || event.ticketId() <= 0) {
            throw new PoisonMessageException("事件缺少合法的 ticketId");
        }
        TicketSnapshot ticket = event.ticket();
        if (ticket == null) {
            throw new PoisonMessageException("事件缺少 ticket 快照");
        }
        if (ticket.priority() == null || !PRIORITIES.contains(ticket.priority())) {
            throw new PoisonMessageException("快照的 priority 不合法");
        }
        if (ticket.status() == null || ticket.status().isBlank() || ticket.status().length() > MAX_STATUS_LENGTH) {
            throw new PoisonMessageException("快照的 status 缺少或不合法");
        }
        if (ticket.assignedTeam() != null && ticket.assignedTeam().length() > MAX_TEAM_LENGTH) {
            throw new PoisonMessageException("快照的 assignedTeam 過長");
        }
        if (ticket.createdAt() == null) {
            throw new PoisonMessageException("快照缺少 createdAt");
        }
        if (ticket.version() == null) {
            throw new PoisonMessageException("快照缺少 version");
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

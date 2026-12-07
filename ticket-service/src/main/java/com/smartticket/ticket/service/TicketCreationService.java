package com.smartticket.ticket.service;

import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.event.TicketCreatedEvent;
import com.smartticket.ticket.event.TicketEventDispatcher;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.sla.SlaDueTimes;
import com.smartticket.ticket.web.RequestIdValve;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * 建單（architecture.md 9.1、5.1）：先在交易外取得 AI 分類，再開交易儲存工單、寫入 SLA 到期時間，
 * 並在同一個交易內執行規則式自動分派（3.4）。交易提交後發布「工單已建立」事件，供 ai-assist-service 呼叫 Jev（5.2）。
 */
@Service
@RequiredArgsConstructor
public class TicketCreationService {

    /** 對應 tickets.requester_id 的欄位長度。 */
    private static final int REQUESTER_ID_MAX_LENGTH = 36;

    private static final Logger LOG = LoggerFactory.getLogger(TicketCreationService.class);

    private final TicketRepository ticketRepository;
    private final AutoAssignmentService autoAssignmentService;
    private final SlaCalculatorProvider slaCalculatorProvider;
    private final Clock clock;
    private final TicketEventDispatcher eventDispatcher;
    private final TicketClassificationService classificationService;
    private final TransactionTemplate transactionTemplate;

    /**
     * 建單權限：三種業務角色皆可，帶兩個以上業務角色視為帳號設定錯誤；須在處理任何請求資料之前呼叫。
     *
     * @throws BusinessException FORBIDDEN
     */
    public void requireCreatePermission(TicketCaller caller) {
        caller.requireAtMostOneBusinessRole();
    }

    /**
     * 建立工單：requester_id 取自呼叫者的 sub，created_at 由伺服器產生，初始狀態 OPEN。
     * AI 分類在交易外呼叫（architecture.md 6.5）；成功時 category、priority、suggested_team 採用 AI 結果，
     * 失敗或停用時採用傳入的 priority、category，suggested_team 為 NULL。分類失敗不讓建單失敗。
     * 自動分派在同一個交易內執行；組別內沒有工程師時工單維持 OPEN，建單不回滾。
     * 交易提交後發布「工單已建立」事件，不論是否分派成功；回滾時不發布，發布失敗只記 ERROR、不讓建單失敗。
     *
     * @return 建立後的工單（已分派時狀態為 ASSIGNED）
     * @throws BusinessException FORBIDDEN：多個業務角色，或 Token 沒有可用的 sub
     */
    public Ticket create(String title, String description, Priority priority, String category,
                         TicketCaller caller) {
        requireCreatePermission(caller);
        String requesterId = caller.userId();
        if (requesterId == null || requesterId.length() > REQUESTER_ID_MAX_LENGTH) {
            // 沒有可作為開單人的身分：不建單
            throw new BusinessException(ErrorCode.FORBIDDEN, "沒有權限執行此操作");
        }

        // 權限與身分都通過後才呼叫 AI；此時尚未開交易，不占資料庫連線與鎖
        TicketClassification classification = classificationService.classify(title, description)
                .orElseGet(() -> new TicketClassification(priority, category, null));

        return transactionTemplate.execute(
                status -> save(title, description, classification, requesterId));
    }

    /** 須在交易內執行：存單、SLA 到期時間、事件登記與自動分派是同一個交易。 */
    private Ticket save(String title, String description, TicketClassification classification,
                        String requesterId) {
        Priority priority = classification.priority();
        String category = classification.category();

        // Asia/Taipei 當地時間，截到微秒，與資料庫精度一致；到期時間與 created_at 使用同一個時間點
        LocalDateTime createdAt = BusinessTimeZone.now(clock).truncatedTo(ChronoUnit.MICROS);
        // 臨時停班只讀一次；到期時間僅供顯示，不在日後重算（architecture.md 3.3）
        SlaDueTimes dueTimes = slaCalculatorProvider.current().dueTimes(priority, createdAt);

        Ticket ticket = new Ticket();
        ticket.setTitle(title);
        ticket.setDescription(description);
        ticket.setPriority(priority);
        ticket.setCategory(category);
        ticket.setSuggestedTeam(classification.suggestedTeam());
        ticket.setRequesterId(requesterId);
        ticket.setStatus(TicketStatus.OPEN);
        ticket.setPausedMinutes(0L);
        ticket.setCreatedAt(createdAt);
        ticket.setResponseDueAt(dueTimes.responseDueAt());
        ticket.setResolutionDueAt(dueTimes.resolutionDueAt());
        Ticket saved = ticketRepository.save(ticket);

        // 登記在交易內、提交後才發布（architecture.md 5.2）；分派結果不影響是否發布。
        // 先於分派登記：提交後會比分派產生的狀態轉移事件先送出。
        eventDispatcher.publishAfterCommit(new TicketCreatedEvent(
                UUID.randomUUID().toString(), saved.getId(), title, description, priority, category,
                MDC.get(RequestIdValve.MDC_KEY)));

        // 必須與儲存在同一個交易內，且 category 已寫入（見 AutoAssignmentService 的說明）
        boolean assigned = autoAssignmentService.assign(saved);

        // 不記標題、描述等使用者輸入
        LOG.info("建立工單 ticketId={} priority={} assigned={}", saved.getId(), priority, assigned);
        return saved;
    }
}

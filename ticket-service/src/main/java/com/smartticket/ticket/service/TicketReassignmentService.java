package com.smartticket.ticket.service;

import com.smartticket.ticket.assignment.AssignmentProperties;
import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.event.TicketEventDispatcher;
import com.smartticket.ticket.event.TicketReassignedEvent;
import com.smartticket.ticket.event.TicketSnapshot;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.web.RequestIdValve;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 轉派工單到另一組（architecture.md 3.4、4.1）。只改組別與負責工程師：狀態不變，
 * 不重算也不更動任何 SLA 欄位與停表紀錄；歷程寫入 status_transitions（from 與 to 為同一狀態）。
 * 狀態沒有改變，因此不發布狀態轉移事件；轉派提交後發布 ticket.reassigned（architecture.md 9.6）。
 */
@Service
@RequiredArgsConstructor
public class TicketReassignmentService {

    /** status_transitions.reason 的欄位長度。 */
    private static final int REASON_LIMIT = 255;

    private final TicketRepository ticketRepository;
    private final StatusTransitionRepository statusTransitionRepository;
    private final AssignmentProperties properties;
    private final AutoAssignmentService assignmentService;
    private final Clock clock;
    private final TicketEventDispatcher eventDispatcher;

    /**
     * 檢查順序：多個業務角色、找不到工單、身分不符、狀態不可轉派、組別不存在、已在該組、組別沒有工程師。
     *
     * @param reason 呼叫者填的原因，可為 null
     * @throws BusinessException 上述任一檢查不符
     */
    @Transactional
    public Ticket reassign(Long ticketId, String team, String reason, TicketCaller caller) {
        caller.requireAtMostOneBusinessRole();
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "找不到工單 " + ticketId));
        TicketTransitionPermission.requireCanReassign(ticket, caller);

        TicketStatus status = ticket.getStatus();
        if (!AutoAssignmentService.UNFINISHED.contains(status)) {
            throw new BusinessException(ErrorCode.REASSIGNMENT_NOT_ALLOWED,
                    "只有 ASSIGNED、PENDING 的工單可以轉派，目前為 " + status);
        }
        List<Long> engineers = properties.teams().get(team);
        if (engineers == null) {
            // 訊息不回填使用者輸入的組別名稱（會寫入 log）
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "請求內容驗證失敗",
                    Map.of("team", "不是已設定的組別"));
        }
        String fromTeam = ticket.getAssignedTeam();
        if (Objects.equals(fromTeam, team)) {
            throw new BusinessException(ErrorCode.REASSIGNMENT_NOT_ALLOWED, "工單已在指定的組別");
        }
        Long engineerId = assignmentService.pickEngineer(engineers)
                .orElseThrow(() -> new BusinessException(ErrorCode.NO_ASSIGNEE_AVAILABLE,
                        "指定的組別沒有可指派的工程師"));

        ticket.setAssignedTeam(team);
        ticket.setAssigneeId(engineerId);

        LocalDateTime now = BusinessTimeZone.now(clock).truncatedTo(ChronoUnit.MICROS);
        StatusTransition history = new StatusTransition();
        history.setTicket(ticket);
        history.setFromStatus(status);
        history.setToStatus(status);
        history.setChangedBy(caller.username());
        history.setChangedAt(now);
        history.setReason(historyReason(fromTeam, team, reason));
        statusTransitionRepository.save(history);

        // 提交後才組出事件；快照 version 為提交時 flush 後的值（architecture.md 6.5）
        String eventId = UUID.randomUUID().toString();
        String requestId = MDC.get(RequestIdValve.MDC_KEY);
        String changedBy = caller.username();
        eventDispatcher.publishReassignedAfterCommit(() -> new TicketReassignedEvent(
                eventId, ticketId, fromTeam, team, changedBy, now, requestId, TicketSnapshot.from(ticket)));

        return ticket;
    }

    private static String historyReason(String fromTeam, String toTeam, String reason) {
        String text = "轉派：" + (fromTeam == null ? "（無組別）" : fromTeam) + " -> " + toTeam;
        if (reason != null && !reason.isBlank()) {
            text += "；" + reason.trim();
        }
        return text.length() <= REASON_LIMIT ? text : text.substring(0, REASON_LIMIT);
    }
}

package com.smartticket.ticket.service;

import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.repository.PauseHistoryRepository;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.sla.SlaCalculator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/** 工單狀態轉移。 */
@Service
@RequiredArgsConstructor
public class TicketTransitionService {

    /** 重開期限：日曆時間 168 小時，含週末（architecture.md 3.2）。 */
    private static final Duration REOPEN_WINDOW = Duration.ofHours(168);

    private final TicketRepository ticketRepository;
    private final StatusTransitionRepository statusTransitionRepository;
    private final PauseHistoryRepository pauseHistoryRepository;
    private final SlaCalculator slaCalculator;
    private final Clock clock;

    /**
     * 轉移工單狀態並寫入一筆歷程，兩者在同一個交易內。
     *
     * @param reason    轉移原因，可為 null
     * @param changedBy 操作者，由呼叫端決定
     * @throws BusinessException 找不到工單、非法轉移或超過重開期限
     */
    @Transactional
    public Ticket transition(Long ticketId, TicketStatus toStatus, String reason, String changedBy) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND,
                        "找不到工單 " + ticketId));

        TicketStatus fromStatus = ticket.getStatus();
        if (!TicketStateMachine.canTransition(fromStatus, toStatus)) {
            throw new BusinessException(ErrorCode.INVALID_STATUS_TRANSITION,
                    "不允許的狀態轉移：" + fromStatus + " -> " + toStatus);
        }

        // 以 Asia/Taipei 當地時間取得，截到微秒，與資料庫可保存的精度一致，避免寫入時進位影響期限判斷
        LocalDateTime now = BusinessTimeZone.now(clock).truncatedTo(ChronoUnit.MICROS);
        if (fromStatus == TicketStatus.RESOLVED && toStatus == TicketStatus.ASSIGNED) {
            checkReopenWindow(ticketId, now);
        }

        ticket.setStatus(toStatus);
        applySla(ticket, fromStatus, toStatus, now);

        StatusTransition history = new StatusTransition();
        history.setTicket(ticket);
        history.setFromStatus(fromStatus);
        history.setToStatus(toStatus);
        history.setChangedBy(changedBy);
        history.setChangedAt(now);
        history.setReason(reason);
        statusTransitionRepository.save(history);

        return ticket;
    }

    /**
     * 依轉移寫入 SLA 欄位（architecture.md 3.2、3.3、8.1），與狀態變更、歷程寫入在同一個交易。
     * 逾期一律以當下的日曆重算，不比對 due time；due time 不在轉移時更動。
     */
    private void applySla(Ticket ticket, TicketStatus fromStatus, TicketStatus toStatus, LocalDateTime now) {
        if (fromStatus == TicketStatus.OPEN && toStatus == TicketStatus.ASSIGNED) {
            // 只在首次進入 Assigned 時寫入；轉派、重開都不更新回應欄位
            if (ticket.getRespondedAt() == null) {
                ticket.setRespondedAt(now);
                ticket.setResponseBreached(slaCalculator.isResponseBreached(
                        ticket.getPriority(), ticket.getCreatedAt(), now));
            }
        } else if (toStatus == TicketStatus.RESOLVED) {
            // 依已結束的停表紀錄以當下日曆重算並寫回，再做逾期判定
            long pausedMinutes = slaCalculator.pausedWorkingMinutes(
                    pauseHistoryRepository.findByTicketIdOrderByEnteredAtAsc(ticket.getId()));
            ticket.setPausedMinutes(pausedMinutes);
            ticket.setResolvedAt(now);
            ticket.setResolutionBreached(slaCalculator.isResolutionBreached(
                    ticket.getPriority(), ticket.getCreatedAt(), now, pausedMinutes));
        } else if (fromStatus == TicketStatus.RESOLVED && toStatus == TicketStatus.ASSIGNED) {
            // 重開不重算 SLA：保留 resolution_due_at，清空解決結果，待再次 Resolved 時重新判定
            ticket.setResolvedAt(null);
            ticket.setResolutionBreached(null);
        }
    }

    /** 以歷程中最近一次轉為 Resolved 的時間起算；剛好到期仍可重開。 */
    private void checkReopenWindow(Long ticketId, LocalDateTime now) {
        LocalDateTime lastResolvedAt = statusTransitionRepository
                .findFirstByTicketIdAndToStatusOrderByChangedAtDesc(ticketId, TicketStatus.RESOLVED)
                .map(StatusTransition::getChangedAt)
                // 資料錯誤（規格未定義）：無法判斷期限就不放行，以系統錯誤呈現
                .orElseThrow(() -> new IllegalStateException(
                        "工單 " + ticketId + " 為 RESOLVED，但歷程中沒有轉為 RESOLVED 的紀錄"));

        if (now.isAfter(lastResolvedAt.plus(REOPEN_WINDOW))) {
            throw new BusinessException(ErrorCode.REOPEN_WINDOW_EXPIRED,
                    "已超過重開期限（Resolved 後 " + REOPEN_WINDOW.toHours() + " 小時），請開新工單");
        }
    }
}

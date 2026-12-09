package com.smartticket.ticket.service;

import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.entity.PauseHistory;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.exception.TicketDataInconsistencyException;
import com.smartticket.ticket.repository.PauseHistoryRepository;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.event.TicketClosedEvent;
import com.smartticket.ticket.event.TicketEventDispatcher;
import com.smartticket.ticket.event.TicketSnapshot;
import com.smartticket.ticket.event.TicketStatusChangedEvent;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.sla.SlaCalculator;
import com.smartticket.ticket.web.RequestIdValve;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/** 工單狀態轉移。 */
@Service
@RequiredArgsConstructor
public class TicketTransitionService {

    /**
     * 重開期限：日曆時間 168 小時，含週末（architecture.md 3.2）。
     * 7 天自動結案（{@link ResolvedTicketAutoCloser}）的到期判定共用本常數，單一來源，兩者的邊界才會一致。
     */
    static final Duration REOPEN_WINDOW = Duration.ofHours(168);

    private final TicketRepository ticketRepository;
    private final StatusTransitionRepository statusTransitionRepository;
    private final PauseHistoryRepository pauseHistoryRepository;
    private final SlaCalculatorProvider slaCalculatorProvider;
    private final Clock clock;
    private final TicketEventDispatcher eventDispatcher;

    /**
     * 使用者經 API 轉移工單狀態：先檢查權限（architecture.md 4.1），操作者記錄呼叫者的名稱。
     * 檢查順序：多個業務角色、找不到工單、呼叫者與工單無關、非法轉移、身分不符，之後才是重開期限與資料一致性。
     * 轉移內容與交易行為見 {@link #apply}。
     *
     * @param reason 轉移原因，可為 null
     * @throws BusinessException 找不到工單、權限不足、非法轉移或超過重開期限
     */
    @Transactional
    public Ticket transitionByUser(Long ticketId, TicketStatus toStatus, String reason, TicketCaller caller) {
        caller.requireAtMostOneBusinessRole();
        Ticket ticket = findTicket(ticketId);
        TicketTransitionPermission.requireRelated(ticket, caller);
        requireLegalTransition(ticket.getStatus(), toStatus);
        TicketTransitionPermission.requireAllowed(ticket, toStatus, caller);
        return apply(ticket, toStatus, reason, caller.username());
    }

    /**
     * 不檢查使用者權限的轉移，只供不代表任何使用者的系統動作使用（操作者記 SYSTEM，architecture.md 9.3）。
     * 刻意維持 package-private，service 套件以外（包含 Controller）無法呼叫；使用者的操作一律走
     * {@link #transitionByUser}。目前的呼叫端為自動分派（{@link AutoAssignmentService}）與
     * 7 天自動結案（{@link ResolvedTicketAutoCloser}）。
     *
     * @param reason    轉移原因，可為 null
     * @param changedBy 操作者，由呼叫端決定
     * @throws BusinessException 找不到工單、非法轉移或超過重開期限
     */
    @Transactional
    Ticket transitionWithoutPermissionCheck(Long ticketId, TicketStatus toStatus, String reason,
                                            String changedBy) {
        Ticket ticket = findTicket(ticketId);
        requireLegalTransition(ticket.getStatus(), toStatus);
        return apply(ticket, toStatus, reason, changedBy);
    }

    private Ticket findTicket(Long ticketId) {
        return ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND,
                        "找不到工單 " + ticketId));
    }

    private static void requireLegalTransition(TicketStatus fromStatus, TicketStatus toStatus) {
        if (!TicketStateMachine.canTransition(fromStatus, toStatus)) {
            throw new BusinessException(ErrorCode.INVALID_STATUS_TRANSITION,
                    "不允許的狀態轉移：" + fromStatus + " -> " + toStatus);
        }
    }

    /**
     * 轉移工單狀態並寫入一筆歷程，進出 Pending 時另寫停表歷程，全部在呼叫端的同一個交易內。
     * <p>
     * 併發衝突回 409 依賴 REPEATABLE READ 隔離層級（MySQL 預設值，專案未另外指定）：
     * 停表一致性檢查必須與讀出工單時看到同一份快照。若在 READ COMMITTED 下，檢查可能讀到
     * 另一個交易剛 commit 的停表紀錄，改丟 {@link TicketDataInconsistencyException}（回 500，交易仍回滾）。
     */
    private Ticket apply(Ticket ticket, TicketStatus toStatus, String reason, String changedBy) {
        Long ticketId = ticket.getId();
        TicketStatus fromStatus = ticket.getStatus();

        // 以 Asia/Taipei 當地時間取得，截到微秒，與資料庫可保存的精度一致，避免寫入時進位影響期限判斷
        LocalDateTime now = BusinessTimeZone.now(clock).truncatedTo(ChronoUnit.MICROS);
        if (fromStatus == TicketStatus.RESOLVED && toStatus == TicketStatus.ASSIGNED) {
            checkReopenWindow(ticketId, now);
        }
        // 結案的解法摘要在寫入任何變更之前讀取，避免查詢觸發 auto flush 提前寫入工單
        String resolution = toStatus == TicketStatus.CLOSED ? lastResolutionReason(ticketId) : null;
        // 臨時停班在本次轉移只讀一次，停表分鐘與逾期判定使用同一份日曆
        SlaCalculator slaCalculator = slaCalculatorProvider.current();

        ticket.setStatus(toStatus);
        // 停表段必須在 SLA 判定之前寫入：進入 Resolved 時的重算要包含剛結束的這一段
        applyPause(ticket, fromStatus, toStatus, reason, now, slaCalculator);
        applySla(ticket, fromStatus, toStatus, now, slaCalculator);

        StatusTransition history = new StatusTransition();
        history.setTicket(ticket);
        history.setFromStatus(fromStatus);
        history.setToStatus(toStatus);
        history.setChangedBy(changedBy);
        history.setChangedAt(now);
        history.setReason(reason);
        statusTransitionRepository.save(history);

        // 交易提交成功後才組出事件並發布；回滾不發布，發布失敗也不影響本次轉移（architecture.md 4、6.4）。
        // 快照在提交後才取：提交時 flush 使 @Version 遞增，此時讀到的 version 即提交後的值（architecture.md 6.5）。
        // 不在交易內提前 flush，以免改變 UPDATE 的時點（衝突與 Jev 寫入的鎖行為依賴提交時才 UPDATE）。
        String eventId = UUID.randomUUID().toString();
        String requestId = MDC.get(RequestIdValve.MDC_KEY);
        eventDispatcher.publishStatusChangedAfterCommit(() -> new TicketStatusChangedEvent(
                eventId, ticketId, fromStatus, toStatus, changedBy, now, requestId, TicketSnapshot.from(ticket)));

        // 轉為 CLOSED：同樣在提交後發布「工單已結案」，供 kb-service 寫入相似工單檢索（architecture.md 5.1、9.6）。
        // 事件內容在交易內已確定，不需要提交後的版本號。
        if (toStatus == TicketStatus.CLOSED) {
            eventDispatcher.publishClosedAfterCommit(new TicketClosedEvent(
                    UUID.randomUUID().toString(), ticketId, ticket.getTitle(), ticket.getDescription(),
                    ticket.getCategory(), ticket.getPriority(), resolution, now, requestId));
        }

        return ticket;
    }

    /** 該工單最後一次轉為 RESOLVED 的轉移原因（解法摘要）；沒有原因時為 null（architecture.md 5.1）。 */
    private String lastResolutionReason(Long ticketId) {
        return statusTransitionRepository
                .findFirstByTicketIdAndToStatusOrderByChangedAtDesc(ticketId, TicketStatus.RESOLVED)
                .map(StatusTransition::getReason)
                .orElse(null);
    }

    /**
     * 進出 Pending 時寫入停表歷程（architecture.md 3.3、8.1），與狀態變更、歷程寫入在同一個交易。
     * <ul>
     *   <li>進入 Pending：新增一筆未結束的紀錄；paused_minutes 不變。</li>
     *   <li>離開 Pending：結束該筆紀錄（保留進入時的原因）。轉為 Assigned 時累加該段的工作時間分鐘；
     *       轉為 Resolved 時由 {@link #applySla} 依全部紀錄重算。</li>
     * </ul>
     *
     * @throws TicketDataInconsistencyException 停表紀錄與工單狀態不一致
     */
    private void applyPause(Ticket ticket, TicketStatus fromStatus, TicketStatus toStatus, String reason,
                            LocalDateTime now, SlaCalculator slaCalculator) {
        if (fromStatus == TicketStatus.PENDING) {
            PauseHistory pause = pauseHistoryRepository.findByTicketIdAndExitedAtIsNull(ticket.getId())
                    // 資料錯誤：不補建紀錄，拒絕轉移
                    .orElseThrow(() -> new TicketDataInconsistencyException(
                            "工單 " + ticket.getId() + " 為 PENDING，但沒有未結束的停表紀錄"));
            pause.setExitedAt(now);
            if (toStatus == TicketStatus.ASSIGNED) {
                ticket.setPausedMinutes(
                        ticket.getPausedMinutes() + slaCalculator.pausedWorkingMinutes(List.of(pause)));
            }
        } else if (toStatus == TicketStatus.PENDING || toStatus == TicketStatus.RESOLVED) {
            if (pauseHistoryRepository.findByTicketIdAndExitedAtIsNull(ticket.getId()).isPresent()) {
                // 資料錯誤：不在 Pending 的工單不應有未結束的停表紀錄
                throw new TicketDataInconsistencyException(
                        "工單 " + ticket.getId() + " 為 " + fromStatus + "，卻有未結束的停表紀錄");
            }
            if (toStatus == TicketStatus.PENDING) {
                PauseHistory pause = new PauseHistory();
                pause.setTicket(ticket);
                pause.setEnteredAt(now);
                pause.setReason(reason);
                pauseHistoryRepository.save(pause);
            }
        }
    }

    /**
     * 依轉移寫入 SLA 欄位（architecture.md 3.2、3.3、8.1），與狀態變更、歷程寫入在同一個交易。
     * 逾期一律以當下的日曆重算，不比對 due time；due time 不在轉移時更動。
     */
    private void applySla(Ticket ticket, TicketStatus fromStatus, TicketStatus toStatus, LocalDateTime now,
                          SlaCalculator slaCalculator) {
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
                .orElseThrow(() -> new TicketDataInconsistencyException(
                        "工單 " + ticketId + " 為 RESOLVED，但歷程中沒有轉為 RESOLVED 的紀錄"));

        if (now.isAfter(lastResolvedAt.plus(REOPEN_WINDOW))) {
            throw new BusinessException(ErrorCode.REOPEN_WINDOW_EXPIRED,
                    "已超過重開期限（Resolved 後 " + REOPEN_WINDOW.toHours() + " 小時），請開新工單");
        }
    }
}

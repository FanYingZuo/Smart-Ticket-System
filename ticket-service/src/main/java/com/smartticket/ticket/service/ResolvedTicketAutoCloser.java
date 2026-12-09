package com.smartticket.ticket.service;

import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.TicketRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 7 天自動結案（architecture.md 3.2，2026-12-07 定案）：把 Resolved 超過 168 小時的工單轉為 Closed。
 * <ul>
 *   <li>對象：status = RESOLVED，且歷程中最近一次轉為 Resolved 的時間距今「嚴格大於」168 小時。
 *       剛好 168 小時仍可重開（與 {@link TicketTransitionService#REOPEN_WINDOW} 共用同一個常數），因此不關閉。</li>
 *   <li>順序：依該 Resolved 時間由舊到新，同時間依 id。</li>
 *   <li>執行：每張工單各自呼叫 {@link TicketTransitionService#transitionWithoutPermissionCheck}，
 *       沿用狀態機的轉移流程（合法性檢查、歷程、事件）；changed_by 為 SYSTEM。</li>
 * </ul>
 * <p>
 * 交易：本類別刻意不加 {@code @Transactional}，掃描與候選查詢不在任何交易內，必須由沒有進行中交易的呼叫端
 * （排程執行緒）使用；每張工單的轉移才各自開一個交易、各自提交或回滾。已成功的不受之後失敗者影響。
 * <p>
 * 失敗與併發：單張失敗（併發衝突、資料不一致、非法轉移等）只記 ERROR（工單 id 與例外類型，不記工單內容與例外原文），
 * 繼續下一張，下次排程再試。與使用者操作同時發生時，由樂觀鎖決定先後。
 * 已超過重開期限的工單無法再被重開，所以掃描後、處理前唯一可能的競爭是使用者先行結案，
 * 這時轉移不合法，依規格同樣記 ERROR 後繼續。
 * <p>
 * request id：排程不在任何請求內，不會設定 MDC；事件的 requestId 為 null、AMQP 不帶 X-Request-Id（9.6）。
 * 已知限制：只考慮單一 ticket-service 實例，沒有分散式鎖；多實例同時掃描時，後到者的轉移會失敗並記 ERROR。
 */
@Component
public class ResolvedTicketAutoCloser {

    /** 自動結案寫入歷程的原因（architecture.md 3.2）。 */
    static final String REASON = "Resolved 超過 7 天自動結案";

    private static final Logger LOG = LoggerFactory.getLogger(ResolvedTicketAutoCloser.class);

    private final TicketRepository ticketRepository;
    private final TicketTransitionService transitionService;
    private final Clock clock;

    public ResolvedTicketAutoCloser(TicketRepository ticketRepository, TicketTransitionService transitionService,
                                    Clock clock) {
        this.ticketRepository = ticketRepository;
        this.transitionService = transitionService;
        this.clock = clock;
    }

    /**
     * 排程入口：執行一次掃描，任何例外（例如資料庫暫時連不上）都只記 ERROR，不往外丟，下一輪照常執行。
     * 只記例外類型：框架例外的原文可能夾帶連線資訊（architecture.md 4.2）。
     */
    public void runScheduled() {
        try {
            closeExpiredResolved();
        } catch (RuntimeException ex) {
            LOG.error("7 天自動結案掃描失敗，略過本輪：例外類型={}", ex.getClass().getSimpleName());
        }
    }

    /**
     * 掃描並關閉所有 Resolved 超過 168 小時的工單。時間取自注入的 {@link Clock}（Asia/Taipei，截到微秒，
     * 與轉移寫入的 changed_at 精度一致）。候選查詢本身失敗時例外會往外丟（由 {@link #runScheduled} 接住）。
     * <p>
     * 有候選時才記一行 INFO 摘要（候選張數、成功張數）；沒有候選不記，避免每個間隔都洗版。
     *
     * @return 成功轉為 Closed 的張數
     */
    public int closeExpiredResolved() {
        LocalDateTime now = BusinessTimeZone.now(clock).truncatedTo(ChronoUnit.MICROS);
        // 到期：now > resolvedAt + 168 小時  <=>  resolvedAt < now - 168 小時；剛好相等不算到期
        LocalDateTime cutoff = now.minus(TicketTransitionService.REOPEN_WINDOW);
        List<Long> candidates = ticketRepository.findAutoCloseCandidateIds(cutoff);

        int closed = 0;
        for (Long ticketId : candidates) {
            try {
                transitionService.transitionWithoutPermissionCheck(
                        ticketId, TicketStatus.CLOSED, REASON, AutoAssignmentService.SYSTEM);
                closed++;
            } catch (RuntimeException ex) {
                // 含樂觀鎖衝突（提交時才丟出）：該張交易已回滾，不影響已成功的與後面的工單
                LOG.error("7 天自動結案失敗，略過此工單，下次排程再試：ticketId={} 例外類型={}",
                        ticketId, ex.getClass().getSimpleName());
            }
        }
        if (!candidates.isEmpty()) {
            LOG.info("7 天自動結案完成：待結案 {} 張，成功 {} 張", candidates.size(), closed);
        }
        return closed;
    }
}

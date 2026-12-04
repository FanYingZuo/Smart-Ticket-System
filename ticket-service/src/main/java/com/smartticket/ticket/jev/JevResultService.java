package com.smartticket.ticket.jev;

import com.smartticket.ticket.repository.TicketRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 把「Jev 判斷結果」寫入工單（architecture.md 5.2、5.3、8.1）。
 * <ul>
 *   <li>只更新五個 Jev 欄位：不經狀態機、不寫轉移歷程、不遞增 version、不更新 updated_at，
 *       避免與使用者的狀態轉移互相造成樂觀鎖衝突。</li>
 *   <li>null 照寫為 NULL（未判斷，不等於否）；重複收到同一張工單的結果直接覆寫（冪等）。</li>
 *   <li>分數先以原值檢查是否在 1.00～5.00（含邊界）：超出範圍的那一項存 NULL 並記 WARN，其餘欄位照常寫入；
 *       範圍內的值以 HALF_UP 四捨五入到兩位小數後寫入。</li>
 *   <li>找不到工單時記 WARN 並正常結束：訊息確認後丟棄，不重試、不進死信佇列。</li>
 *   <li>其他失敗（例如資料庫錯誤）原樣丟出，交給消費端的重試策略。</li>
 *   <li>log 只記工單 id、事件 id 與失敗類型（5.2 日誌）。</li>
 * </ul>
 */
@Service
public class JevResultService {

    static final BigDecimal MIN_SCORE = new BigDecimal("1.00");
    static final BigDecimal MAX_SCORE = new BigDecimal("5.00");
    /** 對應 tickets 分數欄位 DECIMAL(3,2) 的小數位數 */
    private static final int SCORE_SCALE = 2;

    private static final Logger LOG = LoggerFactory.getLogger(JevResultService.class);

    private final TicketRepository ticketRepository;

    public JevResultService(TicketRepository ticketRepository) {
        this.ticketRepository = ticketRepository;
    }

    /**
     * @return true 表示已寫入；false 表示找不到工單，未寫入
     */
    @Transactional
    public boolean apply(JevResultMessage message) {
        BigDecimal difficultyScore = acceptScore(message, "difficultyScore", message.difficultyScore());
        BigDecimal urgencyScore = acceptScore(message, "urgencyScore", message.urgencyScore());
        BigDecimal impactScore = acceptScore(message, "impactScore", message.impactScore());

        int updated = ticketRepository.updateJevResult(message.ticketId(), message.needsEscalation(),
                message.securityIncident(), difficultyScore, urgencyScore, impactScore);
        if (updated == 0) {
            LOG.warn("找不到工單，丟棄 Jev 判斷結果：ticketId={} eventId={}", message.ticketId(), message.eventId());
            return false;
        }
        LOG.info("已寫入 Jev 判斷結果：ticketId={} eventId={}", message.ticketId(), message.eventId());
        return true;
    }

    /**
     * 以原值判斷範圍（不先四捨五入：例如 0.995、5.004 都視為超出範圍）。
     *
     * @return 可寫入的分數；null 表示未判斷或超出範圍
     */
    private static BigDecimal acceptScore(JevResultMessage message, String field, BigDecimal score) {
        if (score == null) {
            return null;
        }
        if (score.compareTo(MIN_SCORE) < 0 || score.compareTo(MAX_SCORE) > 0) {
            // 不記收到的數值，只記工單 id、事件 id 與欄位名稱
            LOG.warn("Jev 分數超出 1.00～5.00，該項存 NULL，其餘欄位照常寫入：ticketId={} eventId={} 欄位={}",
                    message.ticketId(), message.eventId(), field);
            return null;
        }
        return score.setScale(SCORE_SCALE, RoundingMode.HALF_UP);
    }
}

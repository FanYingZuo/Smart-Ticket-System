package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.repository.TicketRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * 補分派（暫定需求，尚無文件條款）：服務啟動完成時，只處理 status=OPEN 的工單，依 created_at 由舊到新逐張，
 * 呼叫 {@link AutoAssignmentService#assign}。名單修改後須重啟才生效，
 * 重啟時即由本流程補派。不提供 API。
 * <p>
 * 每張工單各自一個獨立交易；單張失敗只記 ERROR（只記例外類型），繼續下一張，也不讓啟動失敗。
 * 仍無工程師則維持 Open 並由 assign 記 WARN。responded_at 寫實際指派時間，回應逾期照常判定，
 * 卡在 Open 的時間不另外扣除。
 * <p>
 * 已知限制：補分派執行時若剛好有新單建立，兩邊可能讀到同一份未結案計數而挑到同一位工程師，
 * 負載只會略不平均，不加鎖。
 */
@Component
public class UnassignedTicketRetrier {

    private static final Logger LOG = LoggerFactory.getLogger(UnassignedTicketRetrier.class);

    private final TicketRepository ticketRepository;
    private final AutoAssignmentService autoAssignmentService;
    private final TransactionTemplate transactionTemplate;

    public UnassignedTicketRetrier(TicketRepository ticketRepository,
                                   AutoAssignmentService autoAssignmentService,
                                   PlatformTransactionManager transactionManager) {
        this.ticketRepository = ticketRepository;
        this.autoAssignmentService = autoAssignmentService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        try {
            retryUnassigned();
        } catch (RuntimeException ex) {
            // 例如資料庫暫時連不上：不讓啟動失敗
            LOG.error("啟動時補分派失敗，略過：例外類型={}", ex.getClass().getSimpleName());
        }
    }

    /** @return 補派成功的張數 */
    public int retryUnassigned() {
        List<Ticket> candidates = ticketRepository.findByStatusOrderByCreatedAtAscIdAsc(TicketStatus.OPEN);
        int assigned = 0;
        for (Ticket ticket : candidates) {
            try {
                Boolean ok = transactionTemplate.execute(status -> autoAssignmentService.assign(ticket));
                if (Boolean.TRUE.equals(ok)) {
                    assigned++;
                }
            } catch (RuntimeException ex) {
                LOG.error("補分派失敗，略過此工單：ticketId={} 例外類型={}", ticket.getId(), ex.getClass().getSimpleName());
            }
        }
        if (!candidates.isEmpty()) {
            LOG.info("啟動補分派完成：待分派 {} 張，成功 {} 張", candidates.size(), assigned);
        }
        return assigned;
    }
}

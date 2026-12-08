package com.smartticket.dashboard.service;

import com.smartticket.dashboard.config.BusinessTimeZone;
import com.smartticket.dashboard.entity.TicketSlaView;
import com.smartticket.dashboard.event.TicketSnapshot;
import com.smartticket.dashboard.repository.TicketSlaViewRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 讀取模型的寫入規則（architecture.md 8.4、9.6）：
 * <ul>
 *   <li>事件的快照版本小於或等於已存的 ticket_version：丟棄並記 INFO，不覆寫。重複事件因版本相同而被丟棄，因此是冪等的。</li>
 *   <li>比較新的版本，或還沒有這張工單：以快照覆寫整筆（resolved_at 等欄位也一併覆寫，重開時會清空）。</li>
 *   <li>synced_at 設為當下的 Asia/Taipei 時間，不依賴 JVM 預設時區。</li>
 * </ul>
 * 漏掉的事件由同一張工單的下一則事件補正（architecture.md 8.4 已知限制）。
 */
@Service
public class TicketSlaViewService {

    private static final Logger LOG = LoggerFactory.getLogger(TicketSlaViewService.class);

    private final TicketSlaViewRepository repository;
    private final Clock clock;

    public TicketSlaViewService(TicketSlaViewRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * @param eventId  事件 ID，只用於 log
     * @param ticketId 工單 ID
     * @param snapshot 事件內的工單快照，version 不可為 null
     * @return true 表示已寫入；false 表示版本較舊或相同而丟棄
     */
    @Transactional
    public boolean apply(String eventId, Long ticketId, TicketSnapshot snapshot) {
        // 目前 @RabbitListener 併發為 1，同一張工單的事件不會並行處理；若提高併發，需改為條件式 UPDATE 或加樂觀鎖，
        // 否則較舊事件可能覆寫較新快照（architecture.md 8.4、6.5）
        Optional<TicketSlaView> existing = repository.findById(ticketId);
        if (existing.isPresent() && snapshot.version() <= existing.get().getTicketVersion()) {
            LOG.info("工單快照版本不新於已存版本，已丟棄：eventId={} ticketId={} 事件版本={} 已存版本={}",
                    eventId, ticketId, snapshot.version(), existing.get().getTicketVersion());
            return false;
        }
        LocalDateTime syncedAt = BusinessTimeZone.now(clock);
        // save 對既有的工單以 merge 覆寫全部欄位，快照沒有的值（例如 resolved_at）會被清成 null
        repository.save(toView(ticketId, snapshot, syncedAt));
        return true;
    }

    private static TicketSlaView toView(Long ticketId, TicketSnapshot snapshot, LocalDateTime syncedAt) {
        return new TicketSlaView(
                ticketId,
                snapshot.priority(),
                snapshot.status(),
                snapshot.assignedTeam(),
                snapshot.assigneeId(),
                snapshot.createdAt(),
                snapshot.respondedAt(),
                snapshot.resolvedAt(),
                snapshot.responseBreached(),
                snapshot.resolutionBreached(),
                snapshot.version(),
                syncedAt);
    }
}

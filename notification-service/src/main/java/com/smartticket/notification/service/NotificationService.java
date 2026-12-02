package com.smartticket.notification.service;

import com.smartticket.notification.entity.NotificationHistory;
import com.smartticket.notification.event.TicketStatusChangedEvent;
import com.smartticket.notification.repository.NotificationHistoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 把工單狀態轉移事件寫成通知歷程，以 eventId 做冪等：同一個事件重複投遞只寫入一次。
 * <p>
 * 刻意不加 {@code @Transactional}：兩個並行的消費者同時寫同一個 eventId 時，後到者會因唯一鍵衝突失敗；
 * 若在外層交易內捕捉該例外，交易已被標記為只能回滾。這裡讓每次 repository 呼叫各自一個交易，
 * 捕捉衝突後再確認該事件已存在，視為重複。
 */
@Service
public class NotificationService {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationService.class);

    private final NotificationHistoryRepository repository;
    private final Clock clock;

    public NotificationService(NotificationHistoryRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * @return true 表示新寫入一筆通知；false 表示事件已處理過（重複投遞），未重複寫入
     */
    public boolean record(TicketStatusChangedEvent event) {
        if (repository.existsByEventId(event.eventId())) {
            logDuplicate(event);
            return false;
        }
        NotificationHistory history = new NotificationHistory();
        history.setEventId(event.eventId());
        history.setTicketId(event.ticketId());
        history.setFromStatus(event.fromStatus());
        history.setToStatus(event.toStatus());
        history.setChangedBy(event.changedBy());
        history.setChangedAt(event.changedAt());
        history.setRequestId(event.requestId());
        history.setContent(contentOf(event));
        history.setCreatedAt(LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS));
        try {
            repository.save(history);
        } catch (DataIntegrityViolationException ex) {
            // 並行處理同一個事件：對方已寫入就視為重複；否則是其他資料錯誤，原樣丟出交給重試
            if (repository.existsByEventId(event.eventId())) {
                logDuplicate(event);
                return false;
            }
            throw ex;
        }
        LOG.info("已寫入通知歷程：eventId={} ticketId={} {} -> {}", event.eventId(), event.ticketId(),
                event.fromStatus(), event.toStatus());
        return true;
    }

    static String contentOf(TicketStatusChangedEvent event) {
        return "工單 #" + event.ticketId() + " 狀態由 " + event.fromStatus() + " 變更為 " + event.toStatus()
                + "（操作者：" + event.changedBy() + "）";
    }

    private static void logDuplicate(TicketStatusChangedEvent event) {
        LOG.info("事件已處理過，略過重複投遞：eventId={} ticketId={}", event.eventId(), event.ticketId());
    }
}

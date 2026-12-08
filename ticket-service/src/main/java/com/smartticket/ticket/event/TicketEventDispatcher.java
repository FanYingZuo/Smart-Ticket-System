package com.smartticket.ticket.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.function.Supplier;

/**
 * 在交易提交成功之後才發布事件（architecture.md 4、5.2、6.4）。
 * 交易回滾時不發布；發布失敗只記 ERROR，不讓已提交的轉移或建單失敗，也不回滾。
 * 同一個交易登記多個事件時，依登記順序發布，各自的失敗互不影響。
 */
@Component
public class TicketEventDispatcher {

    private static final Logger LOG = LoggerFactory.getLogger(TicketEventDispatcher.class);

    private final TicketEventPublisher publisher;

    public TicketEventDispatcher(TicketEventPublisher publisher) {
        this.publisher = publisher;
    }

    /**
     * 在轉移交易內呼叫：註冊 afterCommit 回呼。事件由 supplier 在提交之後才組出，
     * 使快照的 version 是提交後的值（architecture.md 6.5）。
     * <p>注意：沒有進行中的交易時（無交易分支）會直接執行 supplier，此時 {@code @Version} 尚未 flush，
     * 快照的 version 可能仍是舊值，不符合 6.5「事件版本必須是提交後的值」。因此呼叫端必須在交易內使用本方法。
     * 目前兩個公開入口（TicketTransitionService 的轉移、TicketReassignmentService 的轉派）都是交易方法，
     * 不會觸發無交易分支。
     */
    public void publishStatusChangedAfterCommit(Supplier<TicketStatusChangedEvent> eventAfterCommit) {
        runAfterCommit(() -> publishStatusChangedSafely(eventAfterCommit));
    }

    /**
     * 在轉派交易內呼叫：提交後組出並發布 ticket.reassigned（architecture.md 9.6）。理由同上。
     * 無交易分支同樣不會得到提交後的 version，呼叫端必須在交易內使用；目前 TicketReassignmentService 為交易方法，不會觸發此分支。
     */
    public void publishReassignedAfterCommit(Supplier<TicketReassignedEvent> eventAfterCommit) {
        runAfterCommit(() -> publishReassignedSafely(eventAfterCommit));
    }

    /**
     * 在建單交易內呼叫：提交後發布「工單已建立」事件，供 ai-assist-service 呼叫 Jev（architecture.md 5.2）。
     * 沒有進行中的交易時（正式程式不會發生）直接發布。
     */
    public void publishAfterCommit(TicketCreatedEvent event) {
        runAfterCommit(() -> publishCreatedSafely(event));
    }

    /**
     * 在轉為 CLOSED 的轉移交易內呼叫：提交後發布「工單已結案」事件（architecture.md 5.1、9.6）。
     * 事件內容在交易內已確定（不含版本號），因此直接傳入；無交易分支同 {@link #publishAfterCommit}。
     */
    public void publishClosedAfterCommit(TicketClosedEvent event) {
        runAfterCommit(() -> publishClosedSafely(event));
    }

    private static void runAfterCommit(Runnable action) {
        // 有交易：登記 afterCommit，事件在提交成功後才發布。
        // 無交易：直接執行，不等待提交；此分支不保證快照 version 為提交後的值，僅供非正式路徑使用（見上方 Javadoc）。
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private void publishStatusChangedSafely(Supplier<TicketStatusChangedEvent> eventAfterCommit) {
        String eventId = null;
        Long ticketId = null;
        try {
            TicketStatusChangedEvent event = eventAfterCommit.get();
            eventId = event.eventId();
            ticketId = event.ticketId();
            publisher.publish(event);
        } catch (Exception ex) {
            // afterCommit 丟出的例外會傳回呼叫端，讓已提交的轉移看起來失敗，所以一律接住。
            // 只記例外類型：框架例外的原文可能夾帶連線資訊（architecture.md 4.2）。
            LOG.error("工單狀態轉移事件發布失敗，轉移已提交，通知不會送出：eventId={} ticketId={} 例外類型={}",
                    eventId, ticketId, ex.getClass().getSimpleName());
        }
    }

    private void publishReassignedSafely(Supplier<TicketReassignedEvent> eventAfterCommit) {
        String eventId = null;
        Long ticketId = null;
        try {
            TicketReassignedEvent event = eventAfterCommit.get();
            eventId = event.eventId();
            ticketId = event.ticketId();
            publisher.publish(event);
        } catch (Exception ex) {
            // 理由同上。轉派已提交，不回滾；只記 eventId、ticketId 與例外類型。
            LOG.error("工單轉派事件發布失敗，轉派已提交，通知不會送出：eventId={} ticketId={} 例外類型={}",
                    eventId, ticketId, ex.getClass().getSimpleName());
        }
    }

    private void publishClosedSafely(TicketClosedEvent event) {
        try {
            publisher.publish(event);
        } catch (Exception ex) {
            // 理由同上。事件含 title、description、resolution，只記 eventId、ticketId 與例外類型。
            LOG.error("工單結案事件發布失敗，轉為 CLOSED 已提交，此工單不會收錄於相似工單檢索：eventId={} ticketId={} 例外類型={}",
                    event.eventId(), event.ticketId(), ex.getClass().getSimpleName());
        }
    }

    private void publishCreatedSafely(TicketCreatedEvent event) {
        try {
            publisher.publish(event);
        } catch (Exception ex) {
            // 理由同上。事件含 title、description，只記 eventId、ticketId 與例外類型（architecture.md 5.2 日誌）。
            // 已知限制：不另做補判斷，這張工單不會有 Jev 標記與分數（5.2 失敗處理）。
            LOG.error("工單已建立事件發布失敗，建單已提交，此工單不會有 Jev 標記與分數：eventId={} ticketId={} 例外類型={}",
                    event.eventId(), event.ticketId(), ex.getClass().getSimpleName());
        }
    }
}

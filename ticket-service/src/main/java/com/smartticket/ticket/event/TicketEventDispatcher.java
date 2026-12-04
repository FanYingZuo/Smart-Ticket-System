package com.smartticket.ticket.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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

    /** 在轉移交易內呼叫：註冊 afterCommit 回呼。沒有進行中的交易時（正式程式不會發生）直接發布。 */
    public void publishAfterCommit(TicketStatusChangedEvent event) {
        runAfterCommit(() -> publishSafely(event));
    }

    /**
     * 在建單交易內呼叫：提交後發布「工單已建立」事件，供 ai-assist-service 呼叫 Jev（architecture.md 5.2）。
     * 沒有進行中的交易時（正式程式不會發生）直接發布。
     */
    public void publishAfterCommit(TicketCreatedEvent event) {
        runAfterCommit(() -> publishCreatedSafely(event));
    }

    private static void runAfterCommit(Runnable action) {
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

    private void publishSafely(TicketStatusChangedEvent event) {
        try {
            publisher.publish(event);
        } catch (Exception ex) {
            // afterCommit 丟出的例外會傳回呼叫端，讓已提交的轉移看起來失敗，所以一律接住。
            // 只記例外類型：框架例外的原文可能夾帶連線資訊（architecture.md 4.2）。
            LOG.error("工單狀態轉移事件發布失敗，轉移已提交，通知不會送出：eventId={} ticketId={} 例外類型={}",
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

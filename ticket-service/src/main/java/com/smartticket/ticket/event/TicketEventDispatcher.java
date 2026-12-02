package com.smartticket.ticket.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 在轉移交易提交成功之後才發布事件（architecture.md 4、6.4）。
 * 交易回滾時不發布；發布失敗只記 ERROR，不讓已提交的轉移失敗，也不回滾。
 */
@Component
public class TicketEventDispatcher {

    private static final Logger LOG = LoggerFactory.getLogger(TicketEventDispatcher.class);

    private final TicketEventPublisher publisher;

    public TicketEventDispatcher(TicketEventPublisher publisher) {
        this.publisher = publisher;
    }

    /** 在交易內呼叫：註冊 afterCommit 回呼。沒有進行中的交易時（正式程式不會發生）直接發布。 */
    public void publishAfterCommit(TicketStatusChangedEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishSafely(event);
                }
            });
        } else {
            publishSafely(event);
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
}

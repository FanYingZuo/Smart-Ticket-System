package com.smartticket.ticket.event;

/**
 * 發布工單事件。實作失敗時丟出例外，由 {@link TicketEventDispatcher} 接住並記 ERROR，
 * 不影響已提交的轉移或建單。
 */
public interface TicketEventPublisher {

    /** 狀態轉移事件（architecture.md 4、6.4） */
    void publish(TicketStatusChangedEvent event);

    /** 「工單已建立」事件（architecture.md 5.2） */
    void publish(TicketCreatedEvent event);

    /** 轉派事件（architecture.md 9.6） */
    void publish(TicketReassignedEvent event);

    /** 結案事件（architecture.md 9.6） */
    void publish(TicketClosedEvent event);
}

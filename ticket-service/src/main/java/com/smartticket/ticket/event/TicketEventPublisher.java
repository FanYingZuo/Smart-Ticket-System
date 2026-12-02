package com.smartticket.ticket.event;

/** 發布工單事件。實作失敗時丟出例外，由 {@link TicketEventDispatcher} 接住並記 ERROR，不影響轉移。 */
public interface TicketEventPublisher {

    void publish(TicketStatusChangedEvent event);
}

package com.smartticket.ticket.event;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** {@code ticket.events.enabled=false} 時使用（例如不需要 RabbitMQ 的測試），不發布任何事件。 */
@Component
@ConditionalOnProperty(prefix = "ticket.events", name = "enabled", havingValue = "false")
public class NoOpTicketEventPublisher implements TicketEventPublisher {

    @Override
    public void publish(TicketStatusChangedEvent event) {
        // 刻意不做事
    }

    @Override
    public void publish(TicketCreatedEvent event) {
        // 刻意不做事
    }

    @Override
    public void publish(TicketReassignedEvent event) {
        // 刻意不做事
    }

    @Override
    public void publish(TicketClosedEvent event) {
        // 刻意不做事
    }
}

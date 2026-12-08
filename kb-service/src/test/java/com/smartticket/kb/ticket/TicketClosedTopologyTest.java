package com.smartticket.kb.ticket;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 消費端拓樸（architecture.md 9.6）：主佇列綁定 ticket.closed，死信佇列與死信 exchange 命名與設定一致。 */
class TicketClosedTopologyTest {

    private final Declarables topology = TicketClosedConsumerConfig.topology();

    private <T extends Declarable> List<T> ofType(Class<T> type) {
        return topology.getDeclarables().stream().filter(type::isInstance).map(type::cast).toList();
    }

    @Test
    void mainQueue_isNamedByConsumerAndEvent_andDeadLettersToDeadLetterExchange() {
        Queue queue = ofType(Queue.class).stream()
                .filter(q -> q.getName().equals("kb.ticket-closed")).findFirst().orElseThrow();

        assertThat(queue.isDurable()).isTrue();
        assertThat(queue.getArguments())
                .containsEntry("x-dead-letter-exchange", "ticket.events.dlx")
                .containsEntry("x-dead-letter-routing-key", "kb.ticket-closed.dead");
    }

    @Test
    void mainQueue_isBoundToTicketClosedRoutingKey_onTicketEventsExchange() {
        Binding binding = ofType(Binding.class).stream()
                .filter(b -> b.getDestination().equals("kb.ticket-closed")).findFirst().orElseThrow();

        assertThat(binding.getExchange()).isEqualTo("ticket.events");
        assertThat(binding.getRoutingKey()).isEqualTo("ticket.closed");
    }

    @Test
    void deadLetterQueue_isBoundToDeadLetterExchangeWithDeadRoutingKey() {
        Queue deadLetterQueue = ofType(Queue.class).stream()
                .filter(q -> q.getName().equals("kb.ticket-closed.dlq")).findFirst().orElseThrow();
        Binding binding = ofType(Binding.class).stream()
                .filter(b -> b.getDestination().equals("kb.ticket-closed.dlq")).findFirst().orElseThrow();

        assertThat(deadLetterQueue.isDurable()).isTrue();
        assertThat(binding.getExchange()).isEqualTo("ticket.events.dlx");
        assertThat(binding.getRoutingKey()).isEqualTo("kb.ticket-closed.dead");
    }

    /** 本服務宣告 topic exchange（同參數、冪等），因此發布端尚未啟動時綁定仍可成功。 */
    @Test
    void declaresTopicExchangeAndDeadLetterExchange() {
        assertThat(ofType(org.springframework.amqp.core.Exchange.class))
                .extracting(org.springframework.amqp.core.Exchange::getName)
                .containsExactlyInAnyOrder("ticket.events", "ticket.events.dlx");
    }
}

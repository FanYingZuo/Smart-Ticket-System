package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Exchange;
import org.springframework.amqp.core.Queue;

/** 消費端拓樸（architecture.md 5.2、9.6）：主佇列綁定 ticket.created，死信佇列與死信 exchange 命名與設定一致。 */
class TicketCreatedTopologyTest {

    private final Declarables topology = TicketCreatedConsumerConfig.topology();

    private <T extends Declarable> List<T> ofType(Class<T> type) {
        return topology.getDeclarables().stream().filter(type::isInstance).map(type::cast).toList();
    }

    @Test
    void mainQueue_isNamedByConsumerAndEvent_andDeadLettersToDeadLetterExchange() {
        Queue queue = ofType(Queue.class).stream()
                .filter(q -> q.getName().equals("ai-assist.ticket-created")).findFirst().orElseThrow();

        assertThat(queue.isDurable()).isTrue();
        assertThat(queue.getArguments())
                .containsEntry("x-dead-letter-exchange", "ticket.events.dlx")
                .containsEntry("x-dead-letter-routing-key", "ai-assist.ticket-created.dead");
    }

    @Test
    void mainQueue_isBoundToTicketCreatedRoutingKey_onTicketEventsExchange() {
        Binding binding = ofType(Binding.class).stream()
                .filter(b -> b.getDestination().equals("ai-assist.ticket-created")).findFirst().orElseThrow();

        assertThat(binding.getExchange()).isEqualTo("ticket.events");
        assertThat(binding.getRoutingKey()).isEqualTo("ticket.created");
    }

    @Test
    void deadLetterQueue_isBoundToDeadLetterExchangeWithDeadRoutingKey() {
        Queue deadLetterQueue = ofType(Queue.class).stream()
                .filter(q -> q.getName().equals("ai-assist.ticket-created.dlq")).findFirst().orElseThrow();
        Binding binding = ofType(Binding.class).stream()
                .filter(b -> b.getDestination().equals("ai-assist.ticket-created.dlq")).findFirst().orElseThrow();

        assertThat(deadLetterQueue.isDurable()).isTrue();
        assertThat(binding.getExchange()).isEqualTo("ticket.events.dlx");
        assertThat(binding.getRoutingKey()).isEqualTo("ai-assist.ticket-created.dead");
    }

    /** 本服務宣告 topic exchange 與死信 exchange（同參數、冪等），發布端尚未啟動時綁定仍可成功。 */
    @Test
    void declaresTopicExchangeAndDeadLetterExchange() {
        assertThat(ofType(Exchange.class))
                .extracting(Exchange::getName)
                .containsExactlyInAnyOrder("ticket.events", "ticket.events.dlx");
    }
}

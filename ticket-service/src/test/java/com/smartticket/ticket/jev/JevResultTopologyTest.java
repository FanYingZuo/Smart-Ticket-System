package com.smartticket.ticket.jev;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

/** 「Jev 判斷結果」的佇列拓樸（architecture.md 5.2 佇列表）。 */
class JevResultTopologyTest {

    private final TopicExchange events = ExchangeBuilder.topicExchange("ticket.events").durable(true).build();
    private final Declarables declarables = JevResultConsumerConfig.topology(events);

    private Queue queue(String name) {
        return declarables.getDeclarablesByType(Queue.class).stream()
                .filter(queue -> queue.getName().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void mainQueue_isDurable_andDeadLettersToDlx() {
        Queue queue = queue("ticket.jev-result");

        assertThat(queue.isDurable()).isTrue();
        assertThat(queue.isAutoDelete()).isFalse();
        assertThat(queue.isExclusive()).isFalse();
        assertThat(queue.getArguments())
                .containsEntry("x-dead-letter-exchange", "ticket.events.dlx")
                .containsEntry("x-dead-letter-routing-key", "ticket.jev-result.dead");
    }

    @Test
    void deadLetterQueue_isDurable_andKeepsMessagesWithoutExpiry() {
        Queue dlq = queue("ticket.jev-result.dlq");

        assertThat(dlq.isDurable()).isTrue();
        assertThat(dlq.getArguments()).doesNotContainKeys("x-message-ttl", "x-max-length", "x-dead-letter-exchange");
    }

    /** 死信 exchange 由消費端宣告；事件 exchange 由發布端設定宣告，這裡只綁定。 */
    @Test
    void declaresOnlyDeadLetterExchange_asDurableDirect() {
        assertThat(declarables.getDeclarablesByType(TopicExchange.class)).isEmpty();
        assertThat(declarables.getDeclarablesByType(DirectExchange.class)).singleElement().satisfies(exchange -> {
            assertThat(exchange.getName()).isEqualTo("ticket.events.dlx");
            assertThat(exchange.isDurable()).isTrue();
        });
    }

    @Test
    void bindings_routeResultsToMainQueue_andDeadLettersToDlq() {
        assertThat(declarables.getDeclarablesByType(Binding.class))
                .extracting(Binding::getExchange, Binding::getRoutingKey, Binding::getDestination)
                .containsExactlyInAnyOrder(
                        tuple("ticket.events", "ticket.jev.result", "ticket.jev-result"),
                        tuple("ticket.events.dlx", "ticket.jev-result.dead", "ticket.jev-result.dlq"));
    }

    @Test
    void names_matchArchitectureTable() {
        assertThat(JevResultTopology.EXCHANGE).isEqualTo("ticket.events");
        assertThat(JevResultTopology.ROUTING_KEY).isEqualTo("ticket.jev.result");
        assertThat(JevResultTopology.QUEUE).isEqualTo("ticket.jev-result");
        assertThat(JevResultTopology.DEAD_LETTER_EXCHANGE).isEqualTo("ticket.events.dlx");
        assertThat(JevResultTopology.DEAD_LETTER_ROUTING_KEY).isEqualTo("ticket.jev-result.dead");
        assertThat(JevResultTopology.DEAD_LETTER_QUEUE).isEqualTo("ticket.jev-result.dlq");
    }
}

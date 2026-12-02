package com.smartticket.notification.config;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;

import static org.assertj.core.api.Assertions.assertThat;

class TopologyConfigTest {

    private final Declarables declarables = new TopologyConfig().ticketEventTopology();

    private Queue queue(String name) {
        return declarables.getDeclarablesByType(Queue.class).stream()
                .filter(queue -> queue.getName().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void mainQueue_isDurable_andDeadLettersToDlx() {
        Queue queue = queue("notification.ticket-status-changed");

        assertThat(queue.isDurable()).isTrue();
        assertThat(queue.getArguments())
                .containsEntry("x-dead-letter-exchange", "ticket.events.dlx")
                .containsEntry("x-dead-letter-routing-key", "notification.ticket-status-changed.dead");
    }

    @Test
    void deadLetterQueue_isDurable_andKeepsMessagesWithoutExpiry() {
        Queue dlq = queue("notification.ticket-status-changed.dlq");

        assertThat(dlq.isDurable()).isTrue();
        assertThat(dlq.getArguments()).doesNotContainKeys("x-message-ttl", "x-max-length", "x-dead-letter-exchange");
    }

    @Test
    void exchanges_areDurable_withExpectedTypes() {
        assertThat(declarables.getDeclarablesByType(TopicExchange.class)).singleElement().satisfies(exchange -> {
            assertThat(exchange.getName()).isEqualTo("ticket.events");
            assertThat(exchange.isDurable()).isTrue();
        });
        assertThat(declarables.getDeclarablesByType(DirectExchange.class)).singleElement().satisfies(exchange -> {
            assertThat(exchange.getName()).isEqualTo("ticket.events.dlx");
            assertThat(exchange.isDurable()).isTrue();
        });
    }

    @Test
    void bindings_routeEventsToMainQueue_andDeadLettersToDlq() {
        assertThat(declarables.getDeclarablesByType(Binding.class))
                .extracting(Binding::getExchange, Binding::getRoutingKey, Binding::getDestination)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("ticket.events", "ticket.status.changed",
                                "notification.ticket-status-changed"),
                        org.assertj.core.groups.Tuple.tuple("ticket.events.dlx",
                                "notification.ticket-status-changed.dead",
                                "notification.ticket-status-changed.dlq"));
    }
}

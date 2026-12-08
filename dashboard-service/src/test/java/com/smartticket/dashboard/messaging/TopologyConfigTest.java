package com.smartticket.dashboard.messaging;

import com.smartticket.dashboard.config.EventTopology;
import com.smartticket.dashboard.config.TopologyConfig;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** 佇列拓樸（architecture.md 9.6）：佇列名稱、死信設定、兩個 routing key 的綁定。 */
class TopologyConfigTest {

    private final Declarables declarables = new TopologyConfig().ticketEventTopology();

    private List<Binding> bindings() {
        return declarables.getDeclarables().stream()
                .filter(Binding.class::isInstance)
                .map(Binding.class::cast)
                .toList();
    }

    @Test
    void queueIsNamedAfterThisServiceAndDeadLettersToDlx() {
        Queue queue = declarables.getDeclarables().stream()
                .filter(Queue.class::isInstance).map(Queue.class::cast)
                .filter(q -> q.getName().equals("dashboard.ticket-events"))
                .findFirst().orElseThrow();

        assertThat(queue.isDurable()).isTrue();
        assertThat(queue.getArguments())
                .containsEntry("x-dead-letter-exchange", "ticket.events.dlx")
                .containsEntry("x-dead-letter-routing-key", "dashboard.ticket-events.dead");
    }

    @Test
    void queueIsBoundToStatusChangedAndReassignedButNotCreated() {
        Set<String> routingKeys = bindings().stream()
                .filter(b -> b.getDestination().equals("dashboard.ticket-events"))
                .map(Binding::getRoutingKey)
                .collect(Collectors.toSet());

        assertThat(routingKeys).containsExactlyInAnyOrder("ticket.status.changed", "ticket.reassigned");
        assertThat(routingKeys).doesNotContain("ticket.created");
    }

    @Test
    void deadLetterQueueIsBoundToDlxWithDeadRoutingKey() {
        Binding deadLetter = bindings().stream()
                .filter(b -> b.getDestination().equals("dashboard.ticket-events.dlq"))
                .findFirst().orElseThrow();

        assertThat(deadLetter.getExchange()).isEqualTo("ticket.events.dlx");
        assertThat(deadLetter.getRoutingKey()).isEqualTo("dashboard.ticket-events.dead");
        assertThat(EventTopology.DEAD_LETTER_ROUTING_KEY).isEqualTo("dashboard.ticket-events.dead");
    }

    @Test
    void declaresEventExchangeAndDeadLetterExchange() {
        Set<String> exchanges = declarables.getDeclarables().stream()
                .map(Declarable::getClass)
                .map(Class::getSimpleName)
                .collect(Collectors.toSet());

        assertThat(exchanges).contains("TopicExchange", "DirectExchange", "Queue", "Binding");
    }
}

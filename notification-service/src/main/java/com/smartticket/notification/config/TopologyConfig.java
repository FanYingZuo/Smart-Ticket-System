package com.smartticket.notification.config;

import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 佇列拓樸（宣告式）：主佇列與死信佇列皆 durable。RabbitAdmin 在連線建立時宣告；
 * 主佇列遭 reject（不放回）時由 broker 依 x-dead-letter-* 轉到死信 exchange，再進死信佇列。
 */
@Configuration(proxyBeanMethods = false)
public class TopologyConfig {

    @Bean
    Declarables ticketEventTopology() {
        TopicExchange events = ExchangeBuilder.topicExchange(EventTopology.EXCHANGE).durable(true).build();
        DirectExchange deadLetterExchange = ExchangeBuilder.directExchange(EventTopology.DEAD_LETTER_EXCHANGE)
                .durable(true).build();
        Queue queue = QueueBuilder.durable(EventTopology.QUEUE)
                .deadLetterExchange(EventTopology.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(EventTopology.DEAD_LETTER_ROUTING_KEY)
                .build();
        Queue deadLetterQueue = QueueBuilder.durable(EventTopology.DEAD_LETTER_QUEUE).build();
        return new Declarables(
                events, deadLetterExchange, queue, deadLetterQueue,
                BindingBuilder.bind(queue).to(events).with(EventTopology.ROUTING_KEY),
                BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange)
                        .with(EventTopology.DEAD_LETTER_ROUTING_KEY));
    }
}

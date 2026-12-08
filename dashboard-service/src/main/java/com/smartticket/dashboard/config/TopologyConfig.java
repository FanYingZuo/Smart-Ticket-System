package com.smartticket.dashboard.config;

import org.springframework.amqp.core.Binding;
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
 * 佇列拓樸（宣告式，architecture.md 9.6）：消費端自行宣告主佇列、綁定與死信佇列，皆 durable。
 * 主佇列遭 reject（不放回）時由 broker 依 x-dead-letter-* 轉到死信 exchange，再進死信佇列。
 * 事件 exchange 與死信 exchange 由其他服務也會宣告，參數相同，重複宣告不衝突。
 */
@Configuration(proxyBeanMethods = false)
public class TopologyConfig {

    @Bean
    public Declarables ticketEventTopology() {
        TopicExchange events = ExchangeBuilder.topicExchange(EventTopology.EXCHANGE).durable(true).build();
        DirectExchange deadLetterExchange = ExchangeBuilder.directExchange(EventTopology.DEAD_LETTER_EXCHANGE)
                .durable(true).build();
        Queue queue = QueueBuilder.durable(EventTopology.QUEUE)
                .deadLetterExchange(EventTopology.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(EventTopology.DEAD_LETTER_ROUTING_KEY)
                .build();
        Queue deadLetterQueue = QueueBuilder.durable(EventTopology.DEAD_LETTER_QUEUE).build();
        Binding statusChanged = BindingBuilder.bind(queue).to(events)
                .with(EventTopology.STATUS_CHANGED_ROUTING_KEY);
        Binding reassigned = BindingBuilder.bind(queue).to(events)
                .with(EventTopology.REASSIGNED_ROUTING_KEY);
        Binding deadLetter = BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange)
                .with(EventTopology.DEAD_LETTER_ROUTING_KEY);
        return new Declarables(events, deadLetterExchange, queue, deadLetterQueue,
                statusChanged, reassigned, deadLetter);
    }
}

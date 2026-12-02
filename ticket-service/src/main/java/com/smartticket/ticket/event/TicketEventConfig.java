package com.smartticket.ticket.event;

import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 宣告事件 exchange（durable）。RabbitAdmin 在第一次連線時建立；連不上 RabbitMQ 不影響服務啟動。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "ticket.events", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TicketEventConfig {

    @Bean
    TopicExchange ticketEventsExchange() {
        return ExchangeBuilder.topicExchange(TicketEventTopology.EXCHANGE).durable(true).build();
    }
}

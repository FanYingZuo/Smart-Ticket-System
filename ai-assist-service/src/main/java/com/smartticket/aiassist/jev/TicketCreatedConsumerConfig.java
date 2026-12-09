package com.smartticket.aiassist.jev;

import com.smartticket.aiassist.messaging.ConsumerRetry;
import com.smartticket.aiassist.messaging.DeadLetterRecoverer;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * 「工單已建立」消費端的拓樸與監聽容器（architecture.md 5.2、第 7 節），比照 kb-service 的消費端。
 * <ul>
 *   <li>拓樸（宣告式，皆 durable）：主佇列綁定 ticket.created；失敗的訊息由 broker 依 x-dead-letter-* 轉到死信 exchange，
 *       再進死信佇列。</li>
 *   <li>容器：本地重試 3 次（1s、2s、4s），用完或遇毒訊息後送死信佇列；失敗的訊息不放回原佇列。</li>
 *   <li>RabbitMQ 連不上或帳密被拒時，容器只在背景重試連線，不讓服務啟動失敗（architecture.md 10）。</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class TicketCreatedConsumerConfig {

    /** 監聽容器重新連線的第一次等待（毫秒） */
    private static final long RECOVERY_INITIAL_INTERVAL_MS = 5_000;
    private static final double RECOVERY_MULTIPLIER = 2.0;
    /** 重新連線等待時間的上限（毫秒） */
    private static final long RECOVERY_MAX_INTERVAL_MS = 60_000;

    @Bean
    Declarables ticketCreatedTopology() {
        return topology();
    }

    /** 拓樸宣告。exchange 與其他服務以同參數宣告，重複宣告不影響既有設定。 */
    static Declarables topology() {
        TopicExchange events = ExchangeBuilder.topicExchange(TicketCreatedTopology.EXCHANGE).durable(true).build();
        DirectExchange deadLetterExchange = ExchangeBuilder.directExchange(TicketCreatedTopology.DEAD_LETTER_EXCHANGE)
                .durable(true).build();
        Queue queue = QueueBuilder.durable(TicketCreatedTopology.QUEUE)
                .deadLetterExchange(TicketCreatedTopology.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(TicketCreatedTopology.DEAD_LETTER_ROUTING_KEY)
                .build();
        Queue deadLetterQueue = QueueBuilder.durable(TicketCreatedTopology.DEAD_LETTER_QUEUE).build();
        return new Declarables(
                events, deadLetterExchange, queue, deadLetterQueue,
                BindingBuilder.bind(queue).to(events).with(TicketCreatedTopology.ROUTING_KEY),
                BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange)
                        .with(TicketCreatedTopology.DEAD_LETTER_ROUTING_KEY));
    }

    @Bean(TicketCreatedTopology.CONTAINER_FACTORY)
    SimpleRabbitListenerContainerFactory ticketCreatedListenerContainerFactory(
            SimpleRabbitListenerContainerFactoryConfigurer configurer, ConnectionFactory connectionFactory,
            RabbitTemplate rabbitTemplate) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        DeadLetterRecoverer recoverer = new DeadLetterRecoverer(rabbitTemplate,
                TicketCreatedTopology.DEAD_LETTER_EXCHANGE, TicketCreatedTopology.DEAD_LETTER_ROUTING_KEY,
                TicketCreatedTopology.DEAD_LETTER_QUEUE);
        factory.setAdviceChain(ConsumerRetry.interceptor(recoverer));
        // 失敗的訊息都不放回原佇列（否則會無限重新投遞）
        factory.setDefaultRequeueRejected(false);
        factory.setContainerCustomizer(container -> {
            // 帳密被拒時不讓容器啟動失敗，改為在背景依間隔重試連線（與連不上 broker 相同）
            container.setPossibleAuthenticationFailureFatal(false);
            container.setRecoveryBackOff(recoveryBackOff());
        });
        return factory;
    }

    /** 5 秒起，每次加倍，上限 60 秒，不限次數。訊息留在 durable 佇列，不會遺失。 */
    private static ExponentialBackOff recoveryBackOff() {
        ExponentialBackOff backOff = new ExponentialBackOff(RECOVERY_INITIAL_INTERVAL_MS, RECOVERY_MULTIPLIER);
        backOff.setMaxInterval(RECOVERY_MAX_INTERVAL_MS);
        backOff.setMaxElapsedTime(Long.MAX_VALUE);
        backOff.setMaxAttempts(Integer.MAX_VALUE);
        return backOff;
    }
}

package com.smartticket.ticket.jev;

import com.smartticket.ticket.messaging.ConsumerRetry;
import com.smartticket.ticket.messaging.ConsumerRetryProperties;
import com.smartticket.ticket.messaging.DeadLetterRecoverer;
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
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.backoff.ExponentialBackOff;

import java.time.Clock;

/**
 * 「Jev 判斷結果」消費端的佇列拓樸與監聽容器（architecture.md 5.2、第 7 節），比照 notification-service。
 * <ul>
 *   <li>拓樸（宣告式，皆 durable）：主佇列綁定既有的 topic exchange；主佇列遭 reject（不放回）時由 broker
 *       依 x-dead-letter-* 轉到死信 exchange，再進死信佇列。RabbitAdmin 在連線建立時宣告；
 *       exchange 由 {@code TicketEventConfig} 宣告，這裡只綁定。</li>
 *   <li>容器：本地重試（間隔遞增，{@code ticket.consumer.retry.*}），用完或遇到毒訊息後送死信佇列；
 *       失敗的訊息不放回原佇列。</li>
 *   <li>RabbitMQ 連不上或帳密被拒時，監聽容器只在背景重試連線，不讓本服務啟動失敗：工單流程不能被
 *       AI 側路拖垮（architecture.md 第 2 節），與發布端「連不上 RabbitMQ 不影響服務啟動」一致。</li>
 *   <li>與發布事件共用 {@code ticket.events.enabled} 開關：false 時本服務完全不使用 RabbitMQ。</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "ticket.events", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ConsumerRetryProperties.class)
public class JevResultConsumerConfig {

    /** 監聽容器重新連線的第一次等待（毫秒） */
    private static final long RECOVERY_INITIAL_INTERVAL_MS = 5_000;
    /** 每次重新連線失敗後等待時間的倍數 */
    private static final double RECOVERY_MULTIPLIER = 2.0;
    /** 重新連線等待時間的上限（毫秒）：broker 恢復後最多再等這麼久才重新連上 */
    private static final long RECOVERY_MAX_INTERVAL_MS = 60_000;

    @Bean
    Declarables jevResultTopology(TopicExchange ticketEventsExchange) {
        return topology(ticketEventsExchange);
    }

    static Declarables topology(TopicExchange events) {
        DirectExchange deadLetterExchange = ExchangeBuilder.directExchange(JevResultTopology.DEAD_LETTER_EXCHANGE)
                .durable(true).build();
        Queue queue = QueueBuilder.durable(JevResultTopology.QUEUE)
                .deadLetterExchange(JevResultTopology.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(JevResultTopology.DEAD_LETTER_ROUTING_KEY)
                .build();
        Queue deadLetterQueue = QueueBuilder.durable(JevResultTopology.DEAD_LETTER_QUEUE).build();
        return new Declarables(
                deadLetterExchange, queue, deadLetterQueue,
                BindingBuilder.bind(queue).to(events).with(JevResultTopology.ROUTING_KEY),
                BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange)
                        .with(JevResultTopology.DEAD_LETTER_ROUTING_KEY));
    }

    /**
     * 本佇列專用的容器工廠（不取代 Spring Boot 預設的工廠）：死信目的地固定為本佇列的死信佇列，
     * 日後新增的監聽器不會誤用。
     */
    @Bean(JevResultTopology.CONTAINER_FACTORY)
    SimpleRabbitListenerContainerFactory jevResultListenerContainerFactory(
            SimpleRabbitListenerContainerFactoryConfigurer configurer, ConnectionFactory connectionFactory,
            ConsumerRetryProperties retryProperties, RabbitTemplate rabbitTemplate, Clock clock) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        DeadLetterRecoverer recoverer = new DeadLetterRecoverer(rabbitTemplate, clock,
                retryProperties.getMaxRetries(), JevResultTopology.DEAD_LETTER_EXCHANGE,
                JevResultTopology.DEAD_LETTER_ROUTING_KEY, JevResultTopology.DEAD_LETTER_QUEUE);
        factory.setAdviceChain(ConsumerRetry.interceptor(retryProperties, recoverer));
        // 不論設定檔如何，失敗的訊息都不放回原佇列（否則會無限重新投遞）
        factory.setDefaultRequeueRejected(false);
        factory.setContainerCustomizer(container -> {
            // spring-rabbit 預設把帳密被拒視為致命錯誤：容器啟動失敗，整個 ticket-service 起不來。
            // 改為與連不上 broker 相同，在背景依下面的間隔重試連線，工單 API 照常運作。
            container.setPossibleAuthenticationFailureFatal(false);
            container.setRecoveryBackOff(recoveryBackOff());
        });
        return factory;
    }

    /**
     * 監聽容器重新連線的間隔：5 秒起，每次加倍，上限 60 秒，不限次數。
     * <p>
     * 帳密被拒時 spring-rabbit 每次重試都記 ERROR 並附完整堆疊，ERROR 會寫進重要層（architecture.md 4.2，
     * 保留 180 天、上限 200 MB）。維持預設的每 5 秒一次，長時間設定錯誤會擠掉舊的重要紀錄，因此拉長間隔。
     * 代價是 broker 恢復後最多延遲 60 秒才重新連上；訊息留在 durable 佇列，不會遺失。
     * <p>
     * 不設次數與總時間上限：用完時 spring-rabbit 會永久停止容器，之後的 Jev 判斷結果都不會再寫入。
     */
    private static ExponentialBackOff recoveryBackOff() {
        ExponentialBackOff backOff = new ExponentialBackOff(RECOVERY_INITIAL_INTERVAL_MS, RECOVERY_MULTIPLIER);
        backOff.setMaxInterval(RECOVERY_MAX_INTERVAL_MS);
        backOff.setMaxElapsedTime(Long.MAX_VALUE);
        backOff.setMaxAttempts(Integer.MAX_VALUE);
        return backOff;
    }
}

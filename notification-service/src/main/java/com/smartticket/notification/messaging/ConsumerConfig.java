package com.smartticket.notification.messaging;

import com.smartticket.notification.config.RetryProperties;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/**
 * 消費端設定：本地重試（間隔遞增）、用完後送死信佇列、失敗的訊息不放回原佇列。
 * Bean 名稱固定為 rabbitListenerContainerFactory，Spring Boot 的預設工廠因此不會建立。
 */
@Configuration(proxyBeanMethods = false)
public class ConsumerConfig {

    /** 與工單、通知歷程一致，時間以 Asia/Taipei 當地時間記錄 */
    @Bean
    Clock notificationClock() {
        return Clock.system(ZoneId.of("Asia/Taipei"));
    }

    @Bean
    DeadLetterRecoverer deadLetterRecoverer(RabbitTemplate rabbitTemplate, Clock notificationClock,
                                            RetryProperties retryProperties) {
        return new DeadLetterRecoverer(rabbitTemplate, notificationClock, retryProperties.getMaxRetries());
    }

    @Bean
    SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
            SimpleRabbitListenerContainerFactoryConfigurer configurer, ConnectionFactory connectionFactory,
            RetryProperties retryProperties, DeadLetterRecoverer deadLetterRecoverer) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        factory.setAdviceChain(ConsumerRetry.interceptor(retryProperties, deadLetterRecoverer));
        // 不論設定檔如何，失敗的訊息都不放回原佇列（否則會無限重新投遞）
        factory.setDefaultRequeueRejected(false);
        return factory;
    }
}

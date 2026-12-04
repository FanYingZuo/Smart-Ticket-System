package com.smartticket.ticket.jev;

import com.smartticket.ticket.event.RabbitTicketEventPublisher;
import com.smartticket.ticket.event.TicketEventPublisher;
import com.smartticket.ticket.messaging.ConsumerRetryProperties;
import org.aopalliance.aop.Advice;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.listener.MessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.retry.interceptor.RetryOperationsInterceptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 正式設定（{@code ticket.events.enabled=true}）下消費端的組裝。不連 RabbitMQ：
 * 測試設定 {@code spring.rabbitmq.listener.simple.auto-startup=false}，監聽容器不啟動；佇列宣告在連線時才執行。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "ticket.events.enabled=true")
class JevResultConsumerWiringTest {

    @Autowired
    private RabbitListenerEndpointRegistry registry;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private ConfigurableEnvironment environment;

    private SimpleMessageListenerContainer container() {
        MessageListenerContainer container = registry.getListenerContainer(JevResultTopology.LISTENER_ID);
        assertThat(container).isInstanceOf(SimpleMessageListenerContainer.class);
        return (SimpleMessageListenerContainer) container;
    }

    @Test
    void listenerContainer_consumesJevResultQueue_withRetryAndWithoutRequeue() {
        SimpleMessageListenerContainer simple = container();

        assertThat(simple.getQueueNames()).containsExactly("ticket.jev-result");
        Advice[] adviceChain = ReflectionTestUtils.invokeMethod(simple, "getAdviceChain");
        assertThat(adviceChain).singleElement().isInstanceOf(RetryOperationsInterceptor.class);
        Boolean requeueRejected = ReflectionTestUtils.invokeMethod(simple, "isDefaultRequeueRejected");
        assertThat(requeueRejected).isFalse();
    }

    /** 實際由 @RabbitListener 建立的容器也套用了工廠的設定：帳密被拒不致命，並以遞增間隔重新連線。 */
    @Test
    void listenerContainer_toleratesAuthenticationFailure_withRecoveryBackOff() {
        SimpleMessageListenerContainer simple = container();

        assertThat(simple.isPossibleAuthenticationFailureFatal()).isFalse();
        BackOff backOff = ReflectionTestUtils.invokeMethod(simple, "getRecoveryBackOff");
        assertThat(backOff).isInstanceOfSatisfying(ExponentialBackOff.class, exponential -> {
            assertThat(exponential.getInitialInterval()).isEqualTo(5_000L);
            assertThat(exponential.getMultiplier()).isEqualTo(2.0);
            assertThat(exponential.getMaxInterval()).isEqualTo(60_000L);
        });
    }

    @Test
    void listenerContainer_isNotStartedInTests() {
        MessageListenerContainer container = registry.getListenerContainer(JevResultTopology.LISTENER_ID);

        assertThat(container.isAutoStartup()).isFalse();
        assertThat(container.isRunning()).isFalse();
    }

    @Test
    void topologyAndPublisher_areActive() {
        Declarables topology = context.getBean("jevResultTopology", Declarables.class);
        assertThat(topology.getDeclarablesByType(Queue.class)).extracting(Queue::getName)
                .containsExactlyInAnyOrder("ticket.jev-result", "ticket.jev-result.dlq");
        assertThat(context.getBean(TicketEventPublisher.class)).isInstanceOf(RabbitTicketEventPublisher.class);
    }

    /**
     * 重試設定的預設值放在 main 的 config/application.yml（與 notification-service 相同的位置，測試也會載入）；
     * 測試的 config/application.properties 把間隔縮到 1ms～5ms，同一位置的 .properties 優先於 .yml。
     */
    @Test
    void retrySettings_comeFromMainConfig_andTestIntervalsOverrideThem() {
        assertThat(sourceOf("ticket.consumer.retry.max-retries")).contains("config/application.yml");
        assertThat(sourceOf("ticket.consumer.retry.multiplier")).contains("config/application.yml");
        assertThat(sourceOf("ticket.consumer.retry.initial-interval")).contains("config/application.properties");
        assertThat(sourceOf("ticket.consumer.retry.max-interval")).contains("config/application.properties");

        ConsumerRetryProperties retry = context.getBean(ConsumerRetryProperties.class);
        assertThat(retry.getMaxRetries()).isEqualTo(3);
        assertThat(retry.getMultiplier()).isEqualTo(2.0);
        assertThat(retry.getInitialInterval()).isEqualTo(Duration.ofMillis(1));
        assertThat(retry.getMaxInterval()).isEqualTo(Duration.ofMillis(5));
    }

    /** 優先序最高、含有此屬性的設定來源名稱（略過 Spring Boot 包裝全部來源的 configurationProperties）。 */
    private String sourceOf(String property) {
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (!"configurationProperties".equals(source.getName()) && source.containsProperty(property)) {
                return source.getName();
            }
        }
        return "（沒有任何來源）";
    }
}

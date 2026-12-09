package com.smartticket.aiassist.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.smartticket.aiassist.messaging.PoisonMessageException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.aopalliance.aop.Advice;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.DirectFieldAccessor;
import org.springframework.boot.autoconfigure.amqp.RabbitProperties;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;

/**
 * 監聽容器的設定（architecture.md 5.2、9.6、10）：用完重試或毒訊息後進死信、失敗的訊息不放回原佇列、
 * 帳密被拒時不讓容器啟動失敗而是在背景重新連線。不需要 RabbitMQ：只建立容器，不啟動。
 */
class TicketCreatedConsumerConfigTest {

    /** 對應容器內部呼叫監聽器的介面形狀：攔截器的 recoverer 以第二個參數為 Message。 */
    interface Delegate {
        void invokeListener(Object channel, Message message) throws Exception;
    }

    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);

    private SimpleMessageListenerContainer container() {
        SimpleRabbitListenerContainerFactory factory = new TicketCreatedConsumerConfig()
                .ticketCreatedListenerContainerFactory(
                        new SimpleRabbitListenerContainerFactoryConfigurer(new RabbitProperties()),
                        mock(ConnectionFactory.class), rabbitTemplate);
        return factory.createListenerContainer();
    }

    private static Object field(Object target, String name) {
        return new DirectFieldAccessor(target).getPropertyValue(name);
    }

    @Test
    void failedMessages_areNotRequeued() {
        assertThat(field(container(), "defaultRequeueRejected")).isEqualTo(false);
    }

    /** 容器的攔截器接到死信：毒訊息第一次失敗就送到死信 exchange，帶死信 routing key。 */
    @Test
    void adviceChain_sendsPoisonMessageToDeadLetterExchange() throws Exception {
        Advice[] chain = (Advice[]) field(container(), "adviceChain");
        assertThat(chain).hasSize(1);
        Delegate target = (channel, message) -> {
            throw new PoisonMessageException("訊息不是合法的 JSON");
        };
        ProxyFactory proxyFactory = new ProxyFactory(target);
        proxyFactory.addAdvice(chain[0]);
        Message message = new Message("x".getBytes(StandardCharsets.UTF_8), new MessageProperties());

        ((Delegate) proxyFactory.getProxy()).invokeListener(null, message);

        verify(rabbitTemplate).send(eq("ticket.events.dlx"), eq("ai-assist.ticket-created.dead"), eq(message));
    }

    /** 帳密被拒（或連不上 broker）都只在背景重試：不致命，間隔 5 秒起、每次加倍、上限 60 秒、不限次數。 */
    @Test
    void connectionProblems_areNotFatal_andRetriedInBackgroundWithBackOff() {
        SimpleMessageListenerContainer container = container();

        assertThat(field(container, "possibleAuthenticationFailureFatal")).isEqualTo(false);
        BackOffExecution execution = ((BackOff) field(container, "recoveryBackOff")).start();
        List<Long> intervals = List.of(execution.nextBackOff(), execution.nextBackOff(), execution.nextBackOff(),
                execution.nextBackOff(), execution.nextBackOff(), execution.nextBackOff());
        assertThat(intervals).containsExactly(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L);
    }

    /** 監聽器掛在本佇列專用的容器工廠與固定的監聽器 id 上。 */
    @Test
    void listener_usesDedicatedContainerFactoryAndQueue() throws NoSuchMethodException {
        RabbitListener annotation = TicketCreatedListener.class.getMethod("onMessage", Message.class)
                .getAnnotation(RabbitListener.class);

        assertThat(annotation.containerFactory()).isEqualTo("ticketCreatedListenerContainerFactory");
        assertThat(annotation.queues()).containsExactly("ai-assist.ticket-created");
        assertThat(annotation.id()).isEqualTo("ticketCreatedListener");
    }
}

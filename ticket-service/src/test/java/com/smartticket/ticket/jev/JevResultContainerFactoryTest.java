package com.smartticket.ticket.jev;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.rabbitmq.client.AuthenticationFailureException;
import com.smartticket.ticket.messaging.ConsumerRetryProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpAuthenticationException;
import org.springframework.amqp.AmqpIllegalStateException;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerEndpoint;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.autoconfigure.amqp.RabbitProperties;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;
import org.springframework.util.backoff.ExponentialBackOff;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 「Jev 判斷結果」監聽容器在 RabbitMQ 帳密被拒時的行為（architecture.md 第 2 節：工單流程不能被 AI 側路拖垮）。
 * 以 {@link JevResultConsumerConfig} 的工廠建立容器，ConnectionFactory 用 mock，不需要 RabbitMQ。
 */
class JevResultContainerFactoryTest {

    private final ConnectionFactory connectionFactory = mock(ConnectionFactory.class);
    private final List<SimpleMessageListenerContainer> started = new ArrayList<>();

    private ListAppender<ILoggingEvent> logAppender;
    private Logger containerLogger;

    @BeforeEach
    void setUp() {
        containerLogger = (Logger) LoggerFactory.getLogger(SimpleMessageListenerContainer.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        containerLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        started.forEach(SimpleMessageListenerContainer::stop);
        containerLogger.detachAppender(logAppender);
    }

    private SimpleMessageListenerContainer createContainer() {
        SimpleRabbitListenerContainerFactory factory = new JevResultConsumerConfig().jevResultListenerContainerFactory(
                new SimpleRabbitListenerContainerFactoryConfigurer(new RabbitProperties()), connectionFactory,
                new ConsumerRetryProperties(), mock(RabbitTemplate.class), Clock.systemUTC());
        SimpleRabbitListenerEndpoint endpoint = new SimpleRabbitListenerEndpoint();
        endpoint.setId(JevResultTopology.LISTENER_ID);
        endpoint.setQueueNames(JevResultTopology.QUEUE);
        endpoint.setMessageListener(message -> {
        });
        return factory.createListenerContainer(endpoint);
    }

    /** 與 broker 拒絕登入時相同的例外鏈：連線工廠把 client 的例外轉成 AmqpAuthenticationException。 */
    private void brokerRejectsCredentials() {
        when(connectionFactory.createConnection()).thenThrow(new AmqpAuthenticationException(
                new AuthenticationFailureException("ACCESS_REFUSED - Login was refused")));
    }

    /** 容器的 log 由背景執行緒寫入：在 appender 的鎖內複製，避免邊寫邊讀。 */
    private List<ILoggingEvent> loggedEvents() {
        synchronized (logAppender) {
            return new ArrayList<>(logAppender.list);
        }
    }

    private static void waitUntil(String description, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("等待逾時：" + description).isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private static boolean isAuthenticationFailureError(ILoggingEvent event) {
        return event.getLevel() == Level.ERROR && event.getThrowableProxy() != null
                && AuthenticationFailureException.class.getName().equals(event.getThrowableProxy().getClassName());
    }

    @Test
    void authenticationFailure_isNotFatal() {
        assertThat(createContainer().isPossibleAuthenticationFailureFatal()).isFalse();
    }

    /** 重新連線間隔 5s、10s、20s、40s，之後固定 60s，且永不停止（停止代表容器永久停擺）。 */
    @Test
    void recoveryBackOff_startsAt5Seconds_doublesUpTo60Seconds_andNeverStops() {
        BackOff backOff = ReflectionTestUtils.invokeMethod(createContainer(), "getRecoveryBackOff");

        assertThat(backOff).isInstanceOfSatisfying(ExponentialBackOff.class, exponential -> {
            assertThat(exponential.getInitialInterval()).isEqualTo(5_000L);
            assertThat(exponential.getMultiplier()).isEqualTo(2.0);
            assertThat(exponential.getMaxInterval()).isEqualTo(60_000L);
            assertThat(exponential.getMaxElapsedTime()).isEqualTo(Long.MAX_VALUE);
            assertThat(exponential.getMaxAttempts()).isEqualTo(Integer.MAX_VALUE);
        });
        BackOffExecution execution = backOff.start();
        assertThat(LongStream.generate(execution::nextBackOff).limit(6).boxed().toList())
                .containsExactly(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L);
        // 連續失敗一個月（每分鐘一次）仍持續重試，不會回傳 STOP
        assertThat(LongStream.generate(execution::nextBackOff).limit(60 * 24 * 31).distinct().boxed().toList())
                .containsExactly(60_000L);
    }

    /**
     * 帳密被拒：容器照常啟動（服務不因此起不來），這次失敗走非致命分支記錄。
     * 第二次連線要等 5 秒以上的重試間隔，這裡不等；重試間隔由上一個測試驗證。
     */
    @Test
    void authenticationFailure_doesNotFailContainerStart_andLogsNonFatalError() throws InterruptedException {
        brokerRejectsCredentials();
        SimpleMessageListenerContainer container = createContainer();
        started.add(container);

        assertThatCode(container::start).doesNotThrowAnyException();

        assertThat(container.isRunning()).isTrue();
        // 兩次連線都在 start() 返回前完成：一次是 start() 開頭的 checkMismatchedQueues（mismatchedQueuesFatal
        // 預設 false，失敗只記 INFO），一次是 consumer 的連線。consumer 連線被拒後才 countDown 啟動用的
        // CountDownLatch，start() 等這個 latch 才返回，因此不會時有時無。
        verify(connectionFactory, atLeast(2)).createConnection();

        // 停止後，等待重試的 consumer 在 200ms 內醒來並記下這次失敗。consumer 沒連上過，stop() 不會等它，所以另外等。
        container.stop();
        waitUntil("帳密被拒的 ERROR（附堆疊）",
                () -> loggedEvents().stream().anyMatch(JevResultContainerFactoryTest::isAuthenticationFailureError));
        // 非致命分支：訊息含 fatal=false，附的是帳密被拒的例外本身（致命分支的頂層例外是 FatalListenerStartupException）。
        // spring-rabbit 對每次帳密被拒都記 ERROR 並附完整堆疊，這是拉長重新連線間隔的原因。
        assertThat(loggedEvents()).anySatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).contains("fatal=false");
            assertThat(event.getThrowableProxy()).isNotNull();
            assertThat(event.getThrowableProxy().getClassName())
                    .isEqualTo(AuthenticationFailureException.class.getName());
        });
    }

    /** 對照：spring-rabbit 的預設值把帳密被拒視為致命錯誤，容器啟動失敗（會讓整個 ticket-service 起不來）。 */
    @Test
    void withSpringRabbitDefault_authenticationFailureFailsContainerStart() throws InterruptedException {
        brokerRejectsCredentials();
        SimpleMessageListenerContainer container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(JevResultTopology.QUEUE);
        container.setMessageListener(message -> {
        });
        started.add(container);

        assertThat(container.isPossibleAuthenticationFailureFatal()).isTrue();
        assertThatThrownBy(container::start)
                .isInstanceOf(AmqpIllegalStateException.class)
                .hasRootCauseInstanceOf(AuthenticationFailureException.class);
        // 失敗的 consumer 隨後在背景停止容器；等它結束，背景的 log 才不會落到下一個測試
        waitUntil("容器停止", () -> !container.isRunning());
    }
}

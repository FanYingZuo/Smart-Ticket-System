package com.smartticket.ticket.autoclose;

import com.smartticket.ticket.service.ResolvedTicketAutoCloser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.FixedDelayTask;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 完整應用程式的設定檔（config/application.yml）：7 天自動結案每 10 分鐘執行一次，第一次延後一個間隔，
 * 使既有測試的 Spring context 啟動時不會被排程干擾。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class AutoCloseApplicationContextTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private AutoCloseProperties properties;

    @Test
    void shippedDefault_isTenMinutes() {
        assertThat(properties.interval()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void scheduleIsRegistered_withTenMinuteIntervalAndInitialDelay() {
        ScheduledAnnotationBeanPostProcessor processor = context.getBean(ScheduledAnnotationBeanPostProcessor.class);

        assertThat(processor.getScheduledTasks()).singleElement().satisfies(scheduled -> {
            assertThat(scheduled.getTask()).isInstanceOf(FixedDelayTask.class);
            FixedDelayTask task = (FixedDelayTask) scheduled.getTask();
            assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofMinutes(10));
            assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(10));
        });
    }

    @Test
    void autoCloserIsAvailableAsBean() {
        assertThat(context.getBeansOfType(ResolvedTicketAutoCloser.class)).hasSize(1);
    }
}

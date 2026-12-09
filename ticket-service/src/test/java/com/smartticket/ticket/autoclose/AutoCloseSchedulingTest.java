package com.smartticket.ticket.autoclose;

import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.service.ResolvedTicketAutoCloser;
import com.smartticket.ticket.service.TicketTransitionService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 排程確實被註冊並會觸發（輕量 Spring context：只含排程設定與自動結案，資料庫與轉移以假物件取代）。
 * 等待一律以「條件成立就結束、有上限」的輪詢，不以固定 sleep 決定成敗。
 */
class AutoCloseSchedulingTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
            .withUserConfiguration(AutoCloseConfig.class, StubConfig.class, ResolvedTicketAutoCloser.class);

    @Configuration(proxyBeanMethods = false)
    static class StubConfig {

        /** 排程實際呼叫候選查詢的次數。 */
        static final AtomicInteger SCANS = new AtomicInteger();

        @Bean
        TicketRepository ticketRepository() {
            SCANS.set(0);
            TicketRepository repository = mock(TicketRepository.class);
            when(repository.findAutoCloseCandidateIds(any())).thenAnswer(invocation -> {
                // 前兩輪掃描失敗（例如資料庫暫時連不上），之後恢復正常
                if (SCANS.incrementAndGet() <= 2) {
                    throw new DataAccessResourceFailureException("jdbc:mysql://secret-host:3306/ticket_db");
                }
                return List.of();
            });
            return repository;
        }

        @Bean
        TicketTransitionService ticketTransitionService() {
            return mock(TicketTransitionService.class);
        }

        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-12-09T02:00:00Z"), BusinessTimeZone.ZONE);
        }
    }

    /** 預設值：10 分鐘一次，第一次執行也延後 10 分鐘；排程已註冊且只有這一個。 */
    @Test
    void defaultSchedule_isFixedDelayOfTenMinutes_withFirstRunAfterOneInterval() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            FixedDelayTask task = onlyScheduledTask(context.getBean(ScheduledAnnotationBeanPostProcessor.class));
            assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofMinutes(10));
            assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(10));
            // 剛啟動不會馬上掃描
            assertThat(StubConfig.SCANS.get()).isZero();
        });
    }

    @Test
    void configuredInterval_isUsedForBothIntervalAndInitialDelay() {
        runner.withPropertyValues("ticket.auto-close.interval=45m").run(context -> {
            FixedDelayTask task = onlyScheduledTask(context.getBean(ScheduledAnnotationBeanPostProcessor.class));
            assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofMinutes(45));
            assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(45));
        });
    }

    /** 排程會重複觸發，且前面的掃描失敗（拋例外）不會使排程中止。 */
    @Test
    void scheduler_firesRepeatedly_andSurvivesFailedScans() {
        runner.withPropertyValues("ticket.auto-close.interval=PT0.02S").run(context -> {
            assertThat(context).hasNotFailed();

            waitUntil("排程至少觸發 5 次", () -> StubConfig.SCANS.get() >= 5);

            // 前兩次失敗、之後仍持續觸發
            assertThat(StubConfig.SCANS.get()).isGreaterThanOrEqualTo(5);
        });
    }

    private static FixedDelayTask onlyScheduledTask(ScheduledAnnotationBeanPostProcessor processor) {
        Set<ScheduledTask> tasks = processor.getScheduledTasks();
        assertThat(tasks).singleElement().satisfies(task -> assertThat(task.getTask()).isInstanceOf(FixedDelayTask.class));
        return (FixedDelayTask) tasks.iterator().next().getTask();
    }

    private static void waitUntil(String description, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("等待逾時：" + description).isLessThan(deadline);
            Thread.sleep(10);
        }
    }
}

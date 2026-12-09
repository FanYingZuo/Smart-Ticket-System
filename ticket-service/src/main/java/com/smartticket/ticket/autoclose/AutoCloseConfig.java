package com.smartticket.ticket.autoclose;

import com.smartticket.ticket.service.ResolvedTicketAutoCloser;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * 啟用排程並註冊 7 天自動結案（architecture.md 3.2）：每隔 {@code ticket.auto-close.interval} 掃描一次。
 * <p>
 * 不使用 {@code @Scheduled}：它只接受 ISO-8601 的時間字串，無法讀 Spring Boot 的 Duration 簡寫（如 10m），
 * 也不會在綁定階段驗證。改以 {@link SchedulingConfigurer} 取用已驗證的 {@link AutoCloseProperties}。
 * <p>
 * 固定延遲（上一輪結束後再等一個間隔），不會重疊執行；第一次執行延後一個間隔，避免服務剛啟動就掃描。
 * 排程動作為 {@link ResolvedTicketAutoCloser#runScheduled}，任何例外都只記 ERROR，不會中止後續排程。
 * 這是專案第一個排程，執行緒由 Spring Boot 自動設定的 TaskScheduler 提供。
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(AutoCloseProperties.class)
public class AutoCloseConfig implements SchedulingConfigurer {

    private final AutoCloseProperties properties;
    private final ResolvedTicketAutoCloser autoCloser;

    public AutoCloseConfig(AutoCloseProperties properties, ResolvedTicketAutoCloser autoCloser) {
        this.properties = properties;
        this.autoCloser = autoCloser;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(
                new FixedDelayTask(autoCloser::runScheduled, properties.interval(), properties.interval()));
    }
}

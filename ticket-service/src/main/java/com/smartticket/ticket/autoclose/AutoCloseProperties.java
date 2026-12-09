package com.smartticket.ticket.autoclose;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * 7 天自動結案排程的設定（architecture.md 3.2），設定於 classpath:/config/application.yml。
 * 只在啟動時綁定，修改後須重啟 ticket-service 才生效。
 *
 * @param interval 兩次掃描之間的間隔，預設 10 分鐘；第一次掃描也在啟動後一個間隔才執行。
 *                 必須大於 0，否則啟動失敗。可寫 ISO-8601（PT10M）或 Spring Boot 的簡寫（10m、600s）。
 */
@ConfigurationProperties(prefix = "ticket.auto-close")
public record AutoCloseProperties(@DefaultValue("PT10M") Duration interval) {

    public AutoCloseProperties {
        if (interval == null || interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("ticket.auto-close.interval 必須大於 0");
        }
    }
}

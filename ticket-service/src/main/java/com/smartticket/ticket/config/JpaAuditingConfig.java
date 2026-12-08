package com.smartticket.ticket.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * JPA Auditing（architecture.md 第 10 節）：由 Auditing 維護 {@code tickets.updated_at}。
 * <p>
 * 時間取自注入的 {@link Clock}（固定使用 Asia/Taipei），測試可固定時間。
 * 不放在 Application 主類別上，避免影響 {@code @WebMvcTest}、{@code @DataJpaTest} 等切片測試。
 * {@code created_at} 不使用 Auditing，仍由建單服務指定（architecture.md 6.5）。
 */
@Configuration(proxyBeanMethods = false)
@EnableJpaAuditing(dateTimeProviderRef = "businessDateTimeProvider")
public class JpaAuditingConfig {

    /** 截到微秒，與資料庫精度一致，寫入時的回應與之後查詢的值才會相同。 */
    @Bean
    DateTimeProvider businessDateTimeProvider(Clock clock) {
        return () -> Optional.of(BusinessTimeZone.now(clock).truncatedTo(ChronoUnit.MICROS));
    }
}

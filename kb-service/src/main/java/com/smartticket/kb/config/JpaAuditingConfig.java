package com.smartticket.kb.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * JPA Auditing（architecture.md 第 10 節）：由 Auditing 維護 {@code articles.created_at}、{@code updated_at}。
 * <p>
 * 時間固定取 Asia/Taipei 當地時間，不依賴 JVM 或容器的預設時區（log.md #29）。
 * kb-service 不依賴 ticket-service，因此時區常數在此自行定義。
 * 不放在 Application 主類別上，避免影響 {@code @WebMvcTest}、{@code @DataJpaTest} 等切片測試。
 */
@Configuration(proxyBeanMethods = false)
@EnableJpaAuditing(dateTimeProviderRef = "businessDateTimeProvider")
public class JpaAuditingConfig {

    /** 與 ticket-service 的工單時區一致（architecture.md 3.3）。 */
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Taipei");

    /** 截到微秒，與資料庫保存精度一致，寫入時的回應與之後查詢的值才會相同。 */
    @Bean
    DateTimeProvider businessDateTimeProvider() {
        return () -> Optional.of(LocalDateTime.now(BUSINESS_ZONE).truncatedTo(ChronoUnit.MICROS));
    }
}

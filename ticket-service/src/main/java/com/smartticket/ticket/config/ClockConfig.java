package com.smartticket.ticket.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    /** 固定使用 Asia/Taipei，與 Entity 回呼取時間的時區一致（見 {@link BusinessTimeZone}）。 */
    @Bean
    Clock clock() {
        return Clock.system(BusinessTimeZone.ZONE);
    }
}

package com.smartticket.dashboard.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    /** 固定使用 Asia/Taipei（見 {@link BusinessTimeZone}）；快照的 synced_at 與死信時間都由此取得。 */
    @Bean
    Clock clock() {
        return Clock.system(BusinessTimeZone.ZONE);
    }
}

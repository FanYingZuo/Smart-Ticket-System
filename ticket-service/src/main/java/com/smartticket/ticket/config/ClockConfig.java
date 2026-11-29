package com.smartticket.ticket.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    /** 使用系統預設時區，與 Entity 既有的 LocalDateTime.now() 一致。 */
    @Bean
    Clock clock() {
        return Clock.systemDefaultZone();
    }
}

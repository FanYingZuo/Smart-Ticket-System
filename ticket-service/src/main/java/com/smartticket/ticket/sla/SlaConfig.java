package com.smartticket.ticket.sla;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 由設定檔的日期清單建立工作日曆；清單只在啟動時讀取，修改後須重啟才生效。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WorkCalendarProperties.class)
public class SlaConfig {

    @Bean
    WorkCalendar workCalendar(WorkCalendarProperties properties) {
        return WorkCalendar.from(properties);
    }

    @Bean
    SlaCalculator slaCalculator(WorkCalendar workCalendar) {
        return new SlaCalculator(workCalendar);
    }
}

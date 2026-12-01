package com.smartticket.ticket.sla;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 由設定檔的日期清單建立年度行事曆；清單只在啟動時讀取，修改後須重啟才生效。
 * 這份日曆不含臨時停班，因此刻意不提供 {@link SlaCalculator} bean：計算 SLA 一律經
 * {@code SlaCalculatorProvider} 取得套用目前臨時停班的計算器。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WorkCalendarProperties.class)
public class SlaConfig {

    @Bean
    WorkCalendar workCalendar(WorkCalendarProperties properties) {
        return WorkCalendar.from(properties);
    }
}

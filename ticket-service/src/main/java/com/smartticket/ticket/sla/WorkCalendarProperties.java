package com.smartticket.ticket.sla;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.util.List;

/**
 * 工作日曆的日期清單（architecture.md 3.3），設定於 classpath:/config/application.yml。
 * 清單於啟動時綁定，修改後須重啟 ticket-service 才生效。
 *
 * @param holidays       休假日：整天不計工作時間（國定假日等事先公告的整天休假；臨時停班登記在資料庫）
 * @param makeupWorkdays 補班日：落在週末但照常上班，按 09:00–18:00 計算
 */
@ConfigurationProperties(prefix = "ticket.sla.calendar")
public record WorkCalendarProperties(
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) List<LocalDate> holidays,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) List<LocalDate> makeupWorkdays) {

    public WorkCalendarProperties {
        holidays = holidays == null ? List.of() : List.copyOf(holidays);
        makeupWorkdays = makeupWorkdays == null ? List.of() : List.copyOf(makeupWorkdays);
    }
}

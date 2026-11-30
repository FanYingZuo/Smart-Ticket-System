package com.smartticket.ticket.config;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 工單時間欄位的固定時區（architecture.md 3.3：Asia/Taipei）。
 * 一律明確指定，不依賴 JVM 或容器的預設時區（容器預設多半是 UTC）。
 */
public final class BusinessTimeZone {

    public static final ZoneId ZONE = ZoneId.of("Asia/Taipei");

    private BusinessTimeZone() {
    }

    /** 目前的 Asia/Taipei 當地時間（Entity 回呼等無法注入 Clock 的地方使用）。 */
    public static LocalDateTime now() {
        return LocalDateTime.now(ZONE);
    }

    /** 依指定時鐘取得 Asia/Taipei 當地時間；不論時鐘本身帶哪個時區，都換算成 Asia/Taipei。 */
    public static LocalDateTime now(Clock clock) {
        return LocalDateTime.ofInstant(clock.instant(), ZONE);
    }
}

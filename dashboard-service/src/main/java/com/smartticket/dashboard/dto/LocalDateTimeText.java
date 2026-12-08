package com.smartticket.dashboard.dto;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Optional;

/**
 * API 傳入的 Asia/Taipei 當地時間文字：ISO-8601，不含時區或偏移量，例如 {@code 2026-12-01T13:00}。
 * 與 ticket-service 臨時停班查詢的參數格式相同（沿用其解析規則）。帶 Z 或偏移量一律不接受。
 */
public final class LocalDateTimeText {

    public static final String FORMAT_MESSAGE =
            "格式須為 yyyy-MM-dd'T'HH:mm[:ss]（Asia/Taipei 當地時間，不含時區）";

    // 資料庫 DATETIME 可保存的年份範圍
    private static final int MIN_YEAR = 1000;
    private static final int MAX_YEAR = 9999;

    private LocalDateTimeText() {
    }

    /** 格式不符、日期不存在或超出可儲存範圍時回傳空值。 */
    public static Optional<LocalDateTime> parse(String text) {
        try {
            LocalDateTime time = LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            return time.getYear() >= MIN_YEAR && time.getYear() <= MAX_YEAR
                    ? Optional.of(time) : Optional.empty();
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }
}

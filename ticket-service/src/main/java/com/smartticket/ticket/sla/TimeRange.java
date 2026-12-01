package com.smartticket.ticket.sla;

import java.time.LocalDateTime;
import java.util.Objects;

/** 一段時間（含起點、不含終點），Asia/Taipei 當地時間。終點必須晚於起點。 */
public record TimeRange(LocalDateTime start, LocalDateTime end) {

    public TimeRange {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (!end.isAfter(start)) {
            throw new IllegalArgumentException("終點須晚於起點：" + start + " - " + end);
        }
    }
}

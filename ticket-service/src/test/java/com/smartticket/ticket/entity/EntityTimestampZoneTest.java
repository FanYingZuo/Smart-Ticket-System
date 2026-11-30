package com.smartticket.ticket.entity;

import com.smartticket.ticket.config.BusinessTimeZone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** JVM 預設時區為 UTC（如容器）時，Entity 回呼取得的時間仍是 Asia/Taipei 當地時間。 */
class EntityTimestampZoneTest {

    private TimeZone original;

    @BeforeEach
    void useUtcAsJvmDefault() {
        original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    @AfterEach
    void restore() {
        TimeZone.setDefault(original);
    }

    @Test
    void ticketCallbacksUseAsiaTaipei() {
        Ticket ticket = new Ticket();
        ticket.onCreate();

        assertCloseToTaipeiNow(ticket.getCreatedAt());
        // 截到微秒，與 Service 取得的轉移時間一致
        assertThat(ticket.getCreatedAt().getNano() % 1_000).isZero();
        assertCloseToTaipeiNow(ticket.getUpdatedAt());

        ticket.setUpdatedAt(null);
        ticket.onUpdate();
        assertCloseToTaipeiNow(ticket.getUpdatedAt());
    }

    @Test
    void ticketKeepsCreatedAtGivenByCaller() {
        LocalDateTime given = LocalDateTime.of(2026, 11, 27, 17, 59);
        Ticket ticket = new Ticket();
        ticket.setCreatedAt(given);

        ticket.onCreate();

        assertThat(ticket.getCreatedAt()).isEqualTo(given);
    }

    @Test
    void statusTransitionCallbackUsesAsiaTaipei() {
        StatusTransition transition = new StatusTransition();
        transition.onCreate();

        assertCloseToTaipeiNow(transition.getChangedAt());
        assertThat(transition.getChangedAt().getNano() % 1_000).isZero();
    }

    @Test
    void businessTimeZoneConvertsClockOfAnyZone() {
        Instant instant = Instant.parse("2026-11-30T01:00:00Z");

        assertThat(BusinessTimeZone.now(Clock.fixed(instant, ZoneOffset.UTC)))
                .isEqualTo(LocalDateTime.of(2026, 11, 30, 9, 0));
    }

    private static void assertCloseToTaipeiNow(LocalDateTime actual) {
        assertThat(actual).isCloseTo(LocalDateTime.now(ZoneId.of("Asia/Taipei")), within(1, ChronoUnit.MINUTES));
    }
}

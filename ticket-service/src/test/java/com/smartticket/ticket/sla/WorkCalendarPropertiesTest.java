package com.smartticket.ticket.sla;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** 日期清單由設定綁定（architecture.md 3.3），範例日期為測試自訂。 */
class WorkCalendarPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(SlaConfig.class);

    @Test
    void bindsIsoDateLists() {
        runner.withPropertyValues(
                        "ticket.sla.calendar.holidays[0]=2026-12-02",
                        "ticket.sla.calendar.holidays[1]=2026-12-25",
                        "ticket.sla.calendar.makeup-workdays=2026-12-05")
                .run(context -> {
                    WorkCalendarProperties properties = context.getBean(WorkCalendarProperties.class);
                    assertThat(properties.holidays())
                            .containsExactly(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 25));
                    assertThat(properties.makeupWorkdays()).containsExactly(LocalDate.of(2026, 12, 5));

                    WorkCalendar calendar = context.getBean(WorkCalendar.class);
                    assertThat(calendar.isWorkday(LocalDate.of(2026, 12, 2))).isFalse();
                    assertThat(calendar.isWorkday(LocalDate.of(2026, 12, 5))).isTrue();
                });
    }

    @Test
    void missingLists_meanNoExtraDates() {
        runner.run(context -> {
            WorkCalendarProperties properties = context.getBean(WorkCalendarProperties.class);
            assertThat(properties.holidays()).isEmpty();
            assertThat(properties.makeupWorkdays()).isEmpty();
        });
    }

    @Test
    void contradictoryLists_failStartup() {
        runner.withPropertyValues(
                        "ticket.sla.calendar.holidays=2026-12-05",
                        "ticket.sla.calendar.makeup-workdays=2026-12-05")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void invalidDate_failsStartup() {
        runner.withPropertyValues("ticket.sla.calendar.holidays=2026/12/02")
                .run(context -> assertThat(context).hasFailed());
    }
}

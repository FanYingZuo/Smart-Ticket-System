package com.smartticket.ticket;

import com.smartticket.ticket.sla.WorkCalendarProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Clock;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class TicketServiceApplicationTests {

    @Autowired
    private Clock clock;

    @Autowired
    private WorkCalendarProperties workCalendarProperties;

    @Test
    void contextLoads() {
    }

    /** 時區明確指定為 Asia/Taipei，不依賴 JVM 或容器預設時區。 */
    @Test
    void clockUsesAsiaTaipei() {
        assertThat(clock.getZone()).isEqualTo(ZoneId.of("Asia/Taipei"));
    }

    /** 正式設定的清單須依官方公告另行確認填入，目前留空。 */
    @Test
    void shippedCalendarListsAreEmpty() {
        assertThat(workCalendarProperties.holidays()).isEmpty();
        assertThat(workCalendarProperties.makeupWorkdays()).isEmpty();
    }
}

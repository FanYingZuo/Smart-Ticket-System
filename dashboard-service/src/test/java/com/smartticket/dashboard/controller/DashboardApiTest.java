package com.smartticket.dashboard.controller;

import com.smartticket.dashboard.entity.TicketSlaView;
import com.smartticket.dashboard.repository.TicketSlaViewRepository;
import com.smartticket.dashboard.security.TestTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDateTime;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SLA 達成率與工程師負載（architecture.md 9.5）：以資料表內的實際資料，走完整的 API 路徑。
 *
 * <p>資料集（工單 → 優先級、建單時間、回應、解決、狀態、工程師）：
 * <ul>
 *   <li>1：P1、12-01 10:00，回應 10:30 未違約，解決 12:00 未違約，CLOSED，工程師 1</li>
 *   <li>2：P1、12-02 10:00，回應 10:30 違約，尚未解決，ASSIGNED，工程師 1</li>
 *   <li>3：P2、12-03 09:00，回應 09:20 未違約，尚未解決，PENDING，工程師 2</li>
 *   <li>4：P3、11-30 09:00，回應 09:10 未違約，解決 09:30 違約，CLOSED，工程師 2</li>
 *   <li>5：P2、12-04 00:00（to 的邊界），尚未回應，OPEN，無工程師</li>
 *   <li>6、7：P1、12-05，尚未回應，ASSIGNED 與 PENDING，工程師 3</li>
 *   <li>8：P1、12-05，CLOSED，工程師 4（沒有未結案工單）</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
class DashboardApiTest {

    private static final String SLA = "/api/dashboard/sla";
    private static final String LOAD = "/api/dashboard/engineer-load";

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) {
        TestTokens.register(registry);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TicketSlaViewRepository repository;

    @BeforeEach
    void seed() {
        // 記憶體資料庫由多個測試類別共用，殘留的資料會改變統計結果
        repository.deleteAll();
        LocalDateTime d1 = LocalDateTime.of(2026, 12, 1, 10, 0);
        save(1L, "P1", "CLOSED", 1L, d1, at(12, 1, 10, 30), false, at(12, 1, 12, 0), false);
        save(2L, "P1", "ASSIGNED", 1L, at(12, 2, 10, 0), at(12, 2, 10, 30), true, null, null);
        save(3L, "P2", "PENDING", 2L, at(12, 3, 9, 0), at(12, 3, 9, 20), false, null, null);
        save(4L, "P3", "CLOSED", 2L, at(11, 30, 9, 0), at(11, 30, 9, 10), false, at(11, 30, 9, 30), true);
        save(5L, "P2", "OPEN", null, at(12, 4, 0, 0), null, null, null, null);
        save(6L, "P1", "ASSIGNED", 3L, at(12, 5, 8, 0), null, null, null, null);
        save(7L, "P1", "PENDING", 3L, at(12, 5, 9, 0), null, null, null, null);
        save(8L, "P1", "CLOSED", 4L, at(12, 5, 10, 0), null, null, null, null);
    }

    private static LocalDateTime at(int month, int day, int hour, int minute) {
        return LocalDateTime.of(2026, month, day, hour, minute);
    }

    private void save(Long id, String priority, String status, Long assignee, LocalDateTime created,
                      LocalDateTime responded, Boolean responseBreached, LocalDateTime resolved,
                      Boolean resolutionBreached) {
        repository.saveAndFlush(new TicketSlaView(id, priority, status, "network", assignee, created, responded,
                resolved, responseBreached, resolutionBreached, 1L, LocalDateTime.of(2026, 12, 8, 12, 0)));
    }

    private ResultActions getAsAdmin(String uri) throws Exception {
        return mockMvc.perform(get(uri).header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("ADMIN")));
    }

    @Test
    void slaWithoutRangeCoversAllTicketsAndRoundsRates() throws Exception {
        getAsAdmin(SLA)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value(nullValue()))
                .andExpect(jsonPath("$.to").value(nullValue()))
                .andExpect(jsonPath("$.priorities.length()").value(3))
                .andExpect(jsonPath("$.priorities[0].priority").value("P1"))
                .andExpect(jsonPath("$.priorities[0].responseTotal").value(2))
                .andExpect(jsonPath("$.priorities[0].responseMet").value(1))
                .andExpect(jsonPath("$.priorities[0].responseRate").value(0.5))
                .andExpect(jsonPath("$.priorities[0].resolutionTotal").value(1))
                .andExpect(jsonPath("$.priorities[0].resolutionMet").value(1))
                .andExpect(jsonPath("$.priorities[0].resolutionRate").value(1.0))
                // P2 只有一筆已回應（未違約），沒有已解決工單
                .andExpect(jsonPath("$.priorities[1].priority").value("P2"))
                .andExpect(jsonPath("$.priorities[1].responseRate").value(1.0))
                .andExpect(jsonPath("$.priorities[1].resolutionTotal").value(0))
                .andExpect(jsonPath("$.priorities[1].resolutionRate").value(nullValue()))
                // P3 的解決超過時限：0 / 1
                .andExpect(jsonPath("$.priorities[2].priority").value("P3"))
                .andExpect(jsonPath("$.priorities[2].resolutionRate").value(0.0))
                // 整體不含 priority；回應 3/4 的已回應工單中 3 筆未違約
                .andExpect(jsonPath("$.overall.priority").doesNotExist())
                .andExpect(jsonPath("$.overall.responseTotal").value(4))
                .andExpect(jsonPath("$.overall.responseMet").value(3))
                .andExpect(jsonPath("$.overall.responseRate").value(0.75))
                .andExpect(jsonPath("$.overall.resolutionTotal").value(2))
                .andExpect(jsonPath("$.overall.resolutionMet").value(1))
                .andExpect(jsonPath("$.overall.resolutionRate").value(0.5));
    }

    @Test
    void fromIsInclusiveAndToIsExclusiveOnCreatedAt() throws Exception {
        // 期間 [12-01 00:00, 12-04 00:00)：工單 1、2、3 在內；工單 4（11-30）與 5（12-04，to 不含）在外
        getAsAdmin(SLA + "?from=2026-12-01T00:00&to=2026-12-04T00:00")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("2026-12-01T00:00:00"))
                .andExpect(jsonPath("$.to").value("2026-12-04T00:00:00"))
                .andExpect(jsonPath("$.priorities[0].responseTotal").value(2))
                .andExpect(jsonPath("$.priorities[0].responseRate").value(0.5))
                .andExpect(jsonPath("$.priorities[1].responseTotal").value(1))
                .andExpect(jsonPath("$.priorities[2].responseTotal").value(0))
                .andExpect(jsonPath("$.priorities[2].responseRate").value(nullValue()))
                .andExpect(jsonPath("$.overall.responseTotal").value(3))
                .andExpect(jsonPath("$.overall.responseMet").value(2))
                .andExpect(jsonPath("$.overall.responseRate").value(0.6667))
                .andExpect(jsonPath("$.overall.resolutionRate").value(1.0));
    }

    @Test
    void boundariesOnCreatedAtAreInclusiveFromAndExclusiveTo() throws Exception {
        // 工單 3 建單於 12-03 09:00：from 等於該時間時含，晚一分鐘就不含
        getAsAdmin(SLA + "?from=2026-12-03T09:00")
                .andExpect(jsonPath("$.priorities[1].responseTotal").value(1));
        getAsAdmin(SLA + "?from=2026-12-03T09:01")
                .andExpect(jsonPath("$.priorities[1].responseTotal").value(0));
        getAsAdmin(SLA + "?to=2026-12-03T09:00")
                .andExpect(jsonPath("$.priorities[1].responseTotal").value(0));
    }

    @Test
    void invalidRangeIsValidationFailed() throws Exception {
        getAsAdmin(SLA + "?from=2026-12-04T00:00&to=2026-12-01T00:00")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.from").exists());
        // from 等於 to 也不合法（to 不含，區間為空）
        getAsAdmin(SLA + "?from=2026-12-01T00:00&to=2026-12-01T00:00")
                .andExpect(status().isBadRequest());
    }

    @Test
    void invalidTimeFormatIsValidationFailed() throws Exception {
        getAsAdmin(SLA + "?from=2026/12/01")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.from").exists());
        getAsAdmin(SLA + "?to=2026-12-01T00:00Z")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.to").exists());
    }

    @Test
    void engineerLoadCountsOnlyOpenTicketsSortedByTotalThenAssignee() throws Exception {
        // 工程師 3：1 張 ASSIGNED + 1 張 PENDING（total 2，排最前）；工程師 1 與 2 各 1 張（同數量依 id 由小到大）
        // 工程師 4 只有 CLOSED，不列出；工單 5 無工程師且為 OPEN，不計入
        getAsAdmin(LOAD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.engineers.length()").value(3))
                .andExpect(jsonPath("$.engineers[0].assigneeId").value(3))
                .andExpect(jsonPath("$.engineers[0].assignedCount").value(1))
                .andExpect(jsonPath("$.engineers[0].pendingCount").value(1))
                .andExpect(jsonPath("$.engineers[0].total").value(2))
                .andExpect(jsonPath("$.engineers[1].assigneeId").value(1))
                .andExpect(jsonPath("$.engineers[1].total").value(1))
                .andExpect(jsonPath("$.engineers[2].assigneeId").value(2))
                .andExpect(jsonPath("$.engineers[2].pendingCount").value(1));
    }

    @Test
    void engineerLoadIsEmptyWhenNothingIsOpen() throws Exception {
        repository.deleteAll();

        getAsAdmin(LOAD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.engineers").isEmpty());
    }

    @Test
    void slaReportWithNoTicketsHasNullRates() throws Exception {
        repository.deleteAll();

        getAsAdmin(SLA)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priorities[0].responseRate").value(nullValue()))
                .andExpect(jsonPath("$.overall.responseRate").value(nullValue()))
                .andExpect(jsonPath("$.overall.resolutionRate").value(nullValue()));
    }
}

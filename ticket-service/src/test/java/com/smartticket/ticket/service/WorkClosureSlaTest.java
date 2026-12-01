package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.entity.WorkClosure;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.repository.WorkClosureRepository;
import com.smartticket.ticket.sla.SlaCalculator;
import com.smartticket.ticket.sla.SlaDueTimes;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * 臨時停班對狀態轉移時 SLA 判定的影響（architecture.md 3.3、8.1）。使用正式設定的空白年度行事曆；
 * 2026-11-30 週一、12-01 週二。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import({TicketTransitionServiceTest.ClockTestConfig.class, WorkClosureSlaTest.QueryCounterConfig.class})
class WorkClosureSlaTest {

    private static final TicketCaller ADMIN = new TicketCaller("admin-id", "admin-user", Set.of("ADMIN"), null);

    @Autowired
    private TicketTransitionService transitionService;

    @Autowired
    private WorkClosureService workClosureService;

    @Autowired
    private SlaCalculatorProvider slaCalculatorProvider;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private WorkClosureRepository workClosureRepository;

    @Autowired
    private TicketTransitionServiceTest.MutableClock clock;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ClosureQueryCounter queryCounter;

    @BeforeEach
    @AfterEach
    void cleanUp() {
        // 記憶體資料庫由多個測試類別共用，殘留的停班會改變其他測試的 SLA 結果
        workClosureRepository.deleteAll();
        ticketRepository.deleteAll();
    }

    /** 建單後才登記的停班（含補登）在進入 Resolved 時生效；取消後時段恢復為工作時間。 */
    @ParameterizedTest(name = "取消={0}")
    @ValueSource(booleans = {false, true})
    void closureRegisteredAfterCreation_appliesToResolutionUnlessCancelled(boolean cancelled) {
        Long id = openTicket(Priority.P1);
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:00");
        WorkClosure closure = register("2026-11-30T10:00", "2026-11-30T12:00");
        if (cancelled) {
            workClosureService.cancel(closure.getId(), ADMIN);
        }

        // 日曆 360 分鐘；扣掉停班 120 後剛好 240
        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T15:00");

        assertThat(reload(id).getResolutionBreached()).isEqualTo(cancelled);
    }

    @ParameterizedTest(name = "取消={0}")
    @ValueSource(booleans = {false, true})
    void p3Response_usesClosureUnlessCancelled(boolean cancelled) {
        Long id = openTicket(Priority.P3);
        WorkClosure closure = register("2026-11-30T13:00", "2026-11-30T15:00");
        if (cancelled) {
            workClosureService.cancel(closure.getId(), ADMIN);
        }

        // 週一 540 + 週二 60 = 600；扣掉停班 120 後為 480
        transitionAt(id, TicketStatus.ASSIGNED, "2026-12-01T10:00");

        assertThat(reload(id).getResponseBreached()).isEqualTo(cancelled);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"P1", "P2"})
    void calendarTimeResponse_ignoresClosure(Priority priority) {
        Long id = openTicket(priority);
        register("2026-11-30T00:00", "2026-12-01T00:00");

        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T10:01");

        assertThat(reload(id).getResponseBreached()).isTrue();
    }

    @Test
    void leavingPending_excludesClosureFromPausedMinutes() {
        Long id = openTicket(Priority.P2);
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");
        transitionAt(id, TicketStatus.PENDING, "2026-11-30T10:00");
        register("2026-11-30T11:00", "2026-11-30T12:00");

        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T13:00");

        assertThat(reload(id).getPausedMinutes()).isEqualTo(120L);
    }

    /** 8.1：事後補登的停班在進入 Resolved 時也反映在先前已累加的停表分鐘；停班與停表重疊不重複扣除。 */
    @Test
    void backdatedClosure_isAppliedWhenPausedMinutesAreRecalculated() {
        Long id = openTicket(Priority.P1);
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:00");
        transitionAt(id, TicketStatus.PENDING, "2026-11-30T10:00");
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T12:00");
        register("2026-11-30T10:00", "2026-11-30T11:00");
        // 登記本身不回頭改工單
        assertThat(reload(id).getPausedMinutes()).isEqualTo(120L);

        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T16:00");

        Ticket ticket = reload(id);
        assertThat(ticket.getPausedMinutes()).isEqualTo(60L);
        // 工作時間 420 − 60 = 360，扣停表 60 = 300 > 240；若停班同時留在停表分鐘（扣 120）會誤判達成
        assertThat(ticket.getResolutionBreached()).isTrue();
    }

    /** 3.3：已定案的結果不因之後的登記或取消而回溯修正；重開後再次 Resolved 才以當下日曆重新判定解決結果。 */
    @Test
    void finalizedResults_areNotRevisedByLaterRegistrationOrCancellation() {
        Long id = openTicket(Priority.P3);
        transitionAt(id, TicketStatus.ASSIGNED, "2026-12-01T10:00");
        transitionAt(id, TicketStatus.PENDING, "2026-12-01T11:00");
        transitionAt(id, TicketStatus.RESOLVED, "2026-12-07T17:00");
        Map<String, Object> resolved = ticketRow(id);
        assertThat(reload(id).getResponseBreached()).isTrue();
        long pausedBefore = reload(id).getPausedMinutes();

        WorkClosure closure = register("2026-11-30T00:00", "2026-12-02T00:00");
        assertThat(ticketRow(id)).isEqualTo(resolved);
        workClosureService.cancel(closure.getId(), ADMIN);
        assertThat(ticketRow(id)).isEqualTo(resolved);

        register("2026-11-30T00:00", "2026-12-02T00:00");
        transitionAt(id, TicketStatus.CLOSED, "2026-12-07T17:30");
        Ticket closed = reload(id);
        assertThat(closed.getPausedMinutes()).isEqualTo(pausedBefore);
        assertThat(closed.getResponseBreached()).isTrue();
        assertThat(closed.getResolutionBreached()).isEqualTo(resolved.get("RESOLUTION_BREACHED"));
    }

    @Test
    void reopenedTicket_isRejudgedWithCurrentCalendarButResponseIsKept() {
        Long id = openTicket(Priority.P3);
        transitionAt(id, TicketStatus.ASSIGNED, "2026-12-01T10:00");
        // 週一起第 6 個工作天，超過 2700
        transitionAt(id, TicketStatus.RESOLVED, "2026-12-07T10:00");
        assertThat(reload(id).getResolutionBreached()).isTrue();
        register("2026-11-30T00:00", "2026-12-01T00:00");

        transitionAt(id, TicketStatus.ASSIGNED, "2026-12-07T10:00");
        transitionAt(id, TicketStatus.RESOLVED, "2026-12-07T10:00");

        Ticket ticket = reload(id);
        assertThat(ticket.getResolutionBreached()).isFalse();
        assertThat(ticket.getResponseBreached()).isTrue();
    }

    /** 每次取得都讀目前資料；已取得的計算器固定不變。建單後登記停班不回頭更新 due time。 */
    @Test
    void provider_readsCurrentDataAndKeepsItsSnapshot() {
        LocalDateTime created = at("2026-11-30T09:00");
        SlaCalculator before = slaCalculatorProvider.current();
        SlaDueTimes originalDue = before.dueTimes(Priority.P1, created);
        Long id = openTicket(Priority.P1);
        Ticket ticket = reload(id);
        ticket.setResolutionDueAt(originalDue.resolutionDueAt());
        ticketRepository.save(ticket);

        WorkClosure closure = register("2026-11-30T09:00", "2026-11-30T11:00");

        assertThat(before.dueTimes(Priority.P1, created)).isEqualTo(originalDue);
        assertThat(slaCalculatorProvider.current().dueTimes(Priority.P1, created).resolutionDueAt())
                .isEqualTo(at("2026-11-30T15:00"));
        workClosureService.cancel(closure.getId(), ADMIN);
        assertThat(slaCalculatorProvider.current().dueTimes(Priority.P1, created)).isEqualTo(originalDue);
        assertThat(reload(id).getResolutionDueAt()).isEqualTo(originalDue.resolutionDueAt());
    }

    /** 一次轉移只讀一次停班資料，停表分鐘與逾期判定不會用到不同的日曆。 */
    @Test
    void transition_readsClosuresOnce() {
        Long id = openTicket(Priority.P2);
        transitionAt(id, TicketStatus.ASSIGNED, "2026-11-30T09:05");
        transitionAt(id, TicketStatus.PENDING, "2026-11-30T10:00");
        queryCounter.count.set(0);

        transitionAt(id, TicketStatus.RESOLVED, "2026-11-30T11:00");

        assertThat(queryCounter.count).hasValue(1);
    }

    @Test
    void register_recordsOperatorAndTimeFromClock() {
        clock.set(at("2026-11-30T08:00:00.123456789"));

        Long id = workClosureService.register(
                at("2026-11-30T13:00:00.000000999"), at("2026-11-30T18:00"), "颱風停班", ADMIN).getId();

        WorkClosure stored = workClosureRepository.findById(id).orElseThrow();
        assertThat(stored.getCreatedBy()).isEqualTo("admin-user");
        assertThat(stored.getCreatedAt()).isEqualTo(at("2026-11-30T08:00:00.123456"));
        assertThat(stored.getStartsAt()).isEqualTo(at("2026-11-30T13:00"));
        assertThat(stored.getCancelledAt()).isNull();
        assertThat(stored.getCancelledBy()).isNull();
    }

    /** 權限在 Service 層也檢查，不依賴 API 層。 */
    @ParameterizedTest(name = "角色 {0}")
    @ValueSource(strings = {"EMPLOYEE", "ENGINEER", "ADMIN,ENGINEER", "ADMIN,EMPLOYEE", "offline_access"})
    void service_rejectsNonAdmin(String roles) {
        TicketCaller caller = new TicketCaller("id", "user", Set.of(roles.split(",")), null);
        Long existing = register("2026-11-30T10:00", "2026-11-30T11:00").getId();

        List<Runnable> operations = List.of(
                () -> workClosureService.register(
                        at("2026-11-30T10:00"), at("2026-11-30T09:00"), "原因", caller),
                () -> workClosureService.search(null, null, false,
                        org.springframework.data.domain.PageRequest.of(0, 20), caller),
                () -> workClosureService.cancel(existing, caller),
                () -> workClosureService.cancel(Long.MAX_VALUE, caller));

        operations.forEach(operation -> {
            BusinessException ex = catchThrowableOfType(operation::run, BusinessException.class);
            assertThat(ex).isNotNull();
            assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
        });
        assertThat(workClosureRepository.findByCancelledAtIsNull()).hasSize(1);
    }

    private WorkClosure register(String startsAt, String endsAt) {
        return workClosureService.register(at(startsAt), at(endsAt), "颱風停班", ADMIN);
    }

    /** 建單時間固定為 2026-11-30 週一 09:00。 */
    private Long openTicket(Priority priority) {
        Ticket ticket = new Ticket();
        ticket.setTitle("停班測試工單");
        ticket.setPriority(priority);
        ticket.setRequesterId("requester-under-test");
        ticket.setCreatedAt(at("2026-11-30T09:00"));
        return ticketRepository.save(ticket).getId();
    }

    private void transitionAt(Long id, TicketStatus to, String time) {
        clock.set(at(time));
        transitionService.transitionWithoutPermissionCheck(id, to, null, "engineer_a");
    }

    private Ticket reload(Long id) {
        return ticketRepository.findById(id).orElseThrow();
    }

    private Map<String, Object> ticketRow(Long id) {
        return jdbcTemplate.queryForMap("SELECT * FROM tickets WHERE id = ?", id);
    }

    private static LocalDateTime at(String text) {
        return LocalDateTime.parse(text);
    }

    /** 計算查詢 work_closures 的次數；SQL 不做任何修改。 */
    static class ClosureQueryCounter implements StatementInspector {

        private final transient AtomicInteger count = new AtomicInteger();

        @Override
        public String inspect(String sql) {
            String normalized = sql.strip().replaceAll("\\s+", " ");
            if (normalized.startsWith("select") && normalized.contains(" from work_closures ")) {
                count.incrementAndGet();
            }
            return sql;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class QueryCounterConfig {

        @Bean
        ClosureQueryCounter closureQueryCounter() {
            return new ClosureQueryCounter();
        }

        @Bean
        HibernatePropertiesCustomizer closureQueryCounterCustomizer(ClosureQueryCounter counter) {
            return properties -> properties.put(AvailableSettings.STATEMENT_INSPECTOR, counter);
        }
    }
}

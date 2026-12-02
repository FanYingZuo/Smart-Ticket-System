package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import com.smartticket.ticket.sla.SlaDueTimes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 建單 Service（architecture.md 9.1、3.4）。刻意不加 @Transactional：讓建單的交易實際 commit，再讀回資料庫驗證。
 * 自動分派沿用 main 設定檔（general: 1、2；NETWORK → network: 3、4）；VOID 對應到名單中不存在的組別，用來模擬無工程師。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "ticket.assignment.category-teams.VOID=void-team")
@Import(TicketTransitionServiceTest.ClockTestConfig.class)
class TicketCreationServiceTest {

    // 2026-11-20 為星期五，上班時段內
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 20, 10, 0, 0);
    private static final String REQUESTER = "bbbbbbbb-0000-4000-8000-000000000002";

    @Autowired
    private TicketCreationService service;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private SlaCalculatorProvider slaCalculatorProvider;

    @Autowired
    private TicketTransitionServiceTest.MutableClock clock;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
        clock.set(NOW);
    }

    private static TicketCaller caller(String role) {
        return new TicketCaller(REQUESTER, "creator-a", Set.of(role), null);
    }

    private Ticket reload(Ticket created) {
        return ticketRepository.findById(created.getId()).orElseThrow();
    }

    @Test
    void create_savesTicketAndAutoAssigns() {
        Ticket created = service.create("螢幕無法顯示", "開機後黑屏", Priority.P2, "NETWORK", caller("EMPLOYEE"));

        Ticket saved = reload(created);
        assertThat(saved.getTitle()).isEqualTo("螢幕無法顯示");
        assertThat(saved.getDescription()).isEqualTo("開機後黑屏");
        assertThat(saved.getPriority()).isEqualTo(Priority.P2);
        assertThat(saved.getCategory()).isEqualTo("NETWORK");
        assertThat(saved.getRequesterId()).isEqualTo(REQUESTER);
        assertThat(saved.getPausedMinutes()).isZero();
        assertThat(saved.getCreatedAt()).isEqualTo(NOW);
        assertThat(saved.getStatus()).isEqualTo(TicketStatus.ASSIGNED);
        assertThat(saved.getAssignedTeam()).isEqualTo("network");
        assertThat(saved.getAssigneeId()).isEqualTo(3L);
        assertThat(saved.getRespondedAt()).isNotNull();
        assertThat(saved.getResponseBreached()).isFalse();
        List<StatusTransition> history = statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(saved.getId());
        assertThat(history).singleElement().satisfies(h -> {
            assertThat(h.getFromStatus()).isEqualTo(TicketStatus.OPEN);
            assertThat(h.getToStatus()).isEqualTo(TicketStatus.ASSIGNED);
            assertThat(h.getChangedBy()).isEqualTo("SYSTEM");
        });
        // 回傳的工單已反映分派結果
        assertThat(created.getStatus()).isEqualTo(TicketStatus.ASSIGNED);
    }

    @Test
    void create_withoutEngineerInTeam_staysOpenAndTicketIsKept() {
        Ticket created = service.create("無人可派", null, Priority.P3, "VOID", caller("EMPLOYEE"));

        Ticket saved = reload(created);
        assertThat(saved.getStatus()).isEqualTo(TicketStatus.OPEN);
        assertThat(saved.getAssigneeId()).isNull();
        assertThat(saved.getAssignedTeam()).isNull();
        assertThat(saved.getRespondedAt()).isNull();
        assertThat(saved.getResponseDueAt()).isNotNull();
        assertThat(statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(saved.getId())).isEmpty();
    }

    @Test
    void create_nullCategoryAndDescription_isAllowed() {
        Ticket saved = reload(service.create("沒有分類", null, Priority.P3, null, caller("EMPLOYEE")));

        assertThat(saved.getCategory()).isNull();
        assertThat(saved.getDescription()).isNull();
        // 沒有分類使用預設組別 general
        assertThat(saved.getAssignedTeam()).isEqualTo("general");
    }

    @Test
    void create_p1_writesDueTimes() {
        Ticket saved = reload(service.create("P1", null, Priority.P1, null, caller("EMPLOYEE")));

        // P1 回應按日曆時間 15 分鐘
        assertThat(saved.getResponseDueAt()).isEqualTo(NOW.plusMinutes(15));
        assertDueTimesMatchCalculator(saved, Priority.P1);
        assertThat(saved.getResolutionDueAt()).isAfter(NOW);
    }

    @Test
    void create_p2_writesDueTimes() {
        Ticket saved = reload(service.create("P2", null, Priority.P2, null, caller("EMPLOYEE")));

        // P2 回應按日曆時間 1 小時
        assertThat(saved.getResponseDueAt()).isEqualTo(NOW.plusHours(1));
        assertDueTimesMatchCalculator(saved, Priority.P2);
        assertThat(saved.getResolutionDueAt()).isAfter(NOW);
    }

    @Test
    void create_p3_writesWorkingTimeDueTimes() {
        Ticket saved = reload(service.create("P3", null, Priority.P3, null, caller("EMPLOYEE")));

        assertDueTimesMatchCalculator(saved, Priority.P3);
        // P3 回應為 1 個工作天，解決為 5 個工作天，皆晚於日曆 1 天、5 天內的起算點
        assertThat(saved.getResponseDueAt()).isAfter(NOW);
        assertThat(saved.getResolutionDueAt()).isAfter(saved.getResponseDueAt());
    }

    @Test
    void create_outsideWorkingHours_dueTimesStartFromNextWorkingPeriod() {
        // 星期六：P3 回應從下一個工作時段（星期一）起算，因此晚於星期一
        clock.set(LocalDateTime.of(2026, 11, 21, 10, 0));
        Ticket saved = reload(service.create("週末建單", null, Priority.P3, null, caller("EMPLOYEE")));

        assertThat(saved.getResponseDueAt()).isAfter(LocalDateTime.of(2026, 11, 23, 9, 0));
        assertDueTimesMatchCalculator(saved, Priority.P3);
    }

    @Test
    void create_allBusinessRolesAreAllowed() {
        for (String role : List.of("EMPLOYEE", "ENGINEER", "ADMIN")) {
            Ticket saved = reload(service.create("角色 " + role, null, Priority.P3, null, caller(role)));
            assertThat(saved.getRequesterId()).isEqualTo(REQUESTER);
        }
    }

    @Test
    void create_noBusinessRole_isNotRejected() {
        TicketCaller noRole = new TicketCaller(REQUESTER, "creator-a", Set.of("offline_access"), null);

        assertThat(reload(service.create("無業務角色", null, Priority.P3, null, noRole)).getId()).isNotNull();
    }

    @Test
    void create_multipleBusinessRoles_isForbiddenAndNothingSaved() {
        TicketCaller multiple = new TicketCaller(REQUESTER, "creator-a", Set.of("EMPLOYEE", "ADMIN"), null);

        assertThatThrownBy(() -> service.create("多角色", null, Priority.P3, null, multiple))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(ticketRepository.count()).isZero();
    }

    @Test
    void create_withoutSubject_isForbiddenAndNothingSaved() {
        TicketCaller noSubject = new TicketCaller(null, "creator-a", Set.of("EMPLOYEE"), null);

        assertThatThrownBy(() -> service.create("沒有 sub", null, Priority.P3, null, noSubject))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(ticketRepository.count()).isZero();
    }

    private void assertDueTimesMatchCalculator(Ticket saved, Priority priority) {
        SlaDueTimes expected = slaCalculatorProvider.current().dueTimes(priority, saved.getCreatedAt());
        assertThat(saved.getResponseDueAt()).isEqualTo(expected.responseDueAt());
        assertThat(saved.getResolutionDueAt()).isEqualTo(expected.resolutionDueAt());
    }
}

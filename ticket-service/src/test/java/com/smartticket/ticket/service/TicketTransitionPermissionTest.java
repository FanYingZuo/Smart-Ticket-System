package com.smartticket.ticket.service;

import com.smartticket.ticket.config.BusinessTimeZone;
import com.smartticket.ticket.entity.PauseHistory;
import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.StatusTransition;
import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.exception.TicketDataInconsistencyException;
import com.smartticket.ticket.repository.PauseHistoryRepository;
import com.smartticket.ticket.repository.StatusTransitionRepository;
import com.smartticket.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * 使用者轉移工單的權限與檢查順序（architecture.md 4.1）。
 * 刻意不加 @Transactional：讓 Service 的交易實際 commit / rollback，再以 JDBC 讀回整列驗證。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class TicketTransitionPermissionTest {

    private static final String REQUESTER = "requester-sub";
    private static final String OTHER_USER = "other-sub";
    private static final long ASSIGNEE = 7L;

    private static final String UNRELATED_MESSAGE = "沒有權限操作此工單";
    private static final String MISCONFIGURED_MESSAGE = "帳號角色設定錯誤，請聯絡系統管理員";

    @Autowired
    private TicketTransitionService service;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private StatusTransitionRepository statusTransitionRepository;

    @Autowired
    private PauseHistoryRepository pauseHistoryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
    }

    /** 呼叫者與工單的關係。MATCHING_ID 表示 Token 的 engineer_id 等於 assignee_id（角色另計）。 */
    enum Relation {
        NONE(false, false),
        REQUESTER_ONLY(true, false),
        MATCHING_ID(false, true),
        REQUESTER_AND_MATCHING_ID(true, true);

        private final boolean requester;
        private final boolean matchingId;

        Relation(boolean requester, boolean matchingId) {
            this.requester = requester;
            this.matchingId = matchingId;
        }
    }

    /** 全部合法轉移 × 三種角色 × 四種關係。 */
    static Stream<Arguments> permissionMatrix() {
        List<List<TicketStatus>> transitions = List.of(
                List.of(TicketStatus.OPEN, TicketStatus.ASSIGNED),
                List.of(TicketStatus.ASSIGNED, TicketStatus.PENDING),
                List.of(TicketStatus.ASSIGNED, TicketStatus.RESOLVED),
                List.of(TicketStatus.PENDING, TicketStatus.ASSIGNED),
                List.of(TicketStatus.PENDING, TicketStatus.RESOLVED),
                List.of(TicketStatus.RESOLVED, TicketStatus.ASSIGNED),
                List.of(TicketStatus.RESOLVED, TicketStatus.CLOSED));
        return transitions.stream().flatMap(transition ->
                Stream.of("EMPLOYEE", "ENGINEER", "ADMIN").flatMap(role ->
                        Stream.of(Relation.values()).map(relation ->
                                Arguments.of(transition.get(0), transition.get(1), role, relation))));
    }

    @ParameterizedTest(name = "{0} -> {1}，{2}，{3}")
    @MethodSource("permissionMatrix")
    void permissionMatrix_isEnforced(TicketStatus from, TicketStatus to, String role, Relation relation) {
        Long id = ticketIn(from);
        TicketCaller caller = caller(relation.requester ? REQUESTER : OTHER_USER, role,
                relation.matchingId ? ASSIGNEE : null);
        // 測試端依 architecture.md 4.1 的對照表獨立判斷預期結果
        boolean assignedEngineer = role.equals("ENGINEER") && relation.matchingId;
        boolean allowed;
        if (from == TicketStatus.OPEN) {
            allowed = false;
        } else if (to == TicketStatus.CLOSED) {
            allowed = relation.requester;
        } else {
            allowed = assignedEngineer;
        }

        if (allowed) {
            int historyCount = histories(id).size();

            service.transitionByUser(id, to, "原因", caller);

            assertThat(reload(id).getStatus()).isEqualTo(to);
            assertThat(histories(id)).hasSize(historyCount + 1);
            assertThat(histories(id).get(historyCount).getChangedBy()).isEqualTo("user-" + role);
        } else {
            assertRejectedUnchanged(id, to, caller, ErrorCode.FORBIDDEN);
        }
    }

    // ---- engineer_id、sub ----

    @Test
    void engineerWithOtherEngineerId_isNotTheAssignee() {
        Long id = ticketIn(TicketStatus.ASSIGNED);

        assertUnrelated(id, TicketStatus.PENDING, caller(OTHER_USER, "ENGINEER", ASSIGNEE + 1));
    }

    @ParameterizedTest(name = "assignee_id={0}")
    @CsvSource(value = {"7", "null"}, nullValues = "null")
    void engineerWithoutEngineerId_cannotActAsAssignee(Long assigneeId) {
        Long id = ticketIn(TicketStatus.ASSIGNED);
        // assignee_id 為 NULL 時，同樣缺少 engineer_id 的 Token 不得視為相符
        jdbcTemplate.update("UPDATE tickets SET assignee_id = ? WHERE id = ?", assigneeId, id);

        assertUnrelated(id, TicketStatus.PENDING, caller(OTHER_USER, "ENGINEER", null));
    }

    @ParameterizedTest(name = "requester_id=\"{0}\"")
    @ValueSource(strings = {"", "requester-sub"})
    void callerWithoutSubject_isNeverTheRequester(String requesterId) {
        Long id = ticketIn(TicketStatus.RESOLVED);
        jdbcTemplate.update("UPDATE tickets SET requester_id = ? WHERE id = ?", requesterId, id);

        assertUnrelated(id, TicketStatus.CLOSED, caller(null, "EMPLOYEE", null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ENGINEER", "ADMIN"})
    void requesterOfAnyRole_canCloseOwnTicket(String role) {
        Long id = ticketIn(TicketStatus.RESOLVED);

        service.transitionByUser(id, TicketStatus.CLOSED, null, caller(REQUESTER, role, null));

        assertThat(reload(id).getStatus()).isEqualTo(TicketStatus.CLOSED);
    }

    /** 開單人的判定與角色無關。 */
    @Test
    void requesterWithoutAnyRole_canCloseOwnTicket() {
        Long id = ticketIn(TicketStatus.RESOLVED);

        service.transitionByUser(id, TicketStatus.CLOSED, null,
                new TicketCaller(REQUESTER, "user-none", Set.of(), null));

        assertThat(reload(id).getStatus()).isEqualTo(TicketStatus.CLOSED);
    }

    // ---- 多個業務角色 ----

    /** 全部兩個與三個業務角色的組合。 */
    static Stream<Set<String>> multipleBusinessRoles() {
        return Stream.of(
                Set.of("EMPLOYEE", "ENGINEER"),
                Set.of("EMPLOYEE", "ADMIN"),
                Set.of("ENGINEER", "ADMIN"),
                Set.of("EMPLOYEE", "ENGINEER", "ADMIN"));
    }

    /** 呼叫者兼具開單人與 engineer_id 相符，轉移本身合法，仍一律拒絕。 */
    @ParameterizedTest
    @MethodSource("multipleBusinessRoles")
    void multipleBusinessRoles_areForbiddenEvenWhenTransitionIsAllowed(Set<String> roles) {
        TicketCaller caller = new TicketCaller(REQUESTER, "user-multi", roles, ASSIGNEE);

        assertMisconfigured(ticketIn(TicketStatus.ASSIGNED), TicketStatus.PENDING, caller);
        assertMisconfigured(ticketIn(TicketStatus.RESOLVED), TicketStatus.CLOSED, caller);
    }

    /** 非法轉移也是 403 而非 409。 */
    @ParameterizedTest
    @MethodSource("multipleBusinessRoles")
    void multipleBusinessRoles_areForbiddenBeforeStateCheck(Set<String> roles) {
        assertMisconfigured(ticketIn(TicketStatus.CLOSED), TicketStatus.ASSIGNED,
                new TicketCaller(REQUESTER, "user-multi", roles, ASSIGNEE));
    }

    /** 工單不存在也是 403 而非 404。 */
    @ParameterizedTest
    @MethodSource("multipleBusinessRoles")
    void multipleBusinessRoles_areForbiddenBeforeTicketLookup(Set<String> roles) {
        BusinessException ex = rejection(999_999L, TicketStatus.ASSIGNED,
                new TicketCaller(OTHER_USER, "user-multi", roles, null));

        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
        assertThat(ex.getMessage()).isEqualTo(MISCONFIGURED_MESSAGE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPLOYEE", "ENGINEER", "ADMIN"})
    void singleBusinessRoleWithKeycloakRoles_isNotAffected(String role) {
        Long id = ticketIn(TicketStatus.RESOLVED);

        service.transitionByUser(id, TicketStatus.CLOSED, null, new TicketCaller(REQUESTER, "user-" + role,
                Set.of(role, "offline_access", "uma_authorization", "default-roles-smart-ticket"), null));

        assertThat(reload(id).getStatus()).isEqualTo(TicketStatus.CLOSED);
    }

    // ---- 檢查順序 ----

    @Test
    void unknownTicket_isNotFoundEvenForUnrelatedCaller() {
        BusinessException ex = rejection(999_999L, TicketStatus.ASSIGNED, caller(OTHER_USER, "ADMIN", null));

        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TICKET_NOT_FOUND);
    }

    /** 無關的呼叫者不論轉移是否合法、期限是否已過，都只得到同一個不透露工單資訊的 403。 */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "CLOSED, ASSIGNED",
            "OPEN, RESOLVED",
            "OPEN, ASSIGNED",
            "ASSIGNED, ASSIGNED",
            "RESOLVED, CLOSED",
            "RESOLVED, PENDING"})
    void unrelatedCaller_getsGenericForbiddenBeforeStateCheck(TicketStatus from, TicketStatus to) {
        Long id = ticketIn(from);

        assertUnrelated(id, to, caller(OTHER_USER, "ENGINEER", ASSIGNEE + 1));
    }

    @ParameterizedTest(name = "{0} -> {1}，{2}")
    @CsvSource({
            "CLOSED, ASSIGNED, requester",
            "OPEN, RESOLVED, requester",
            "ASSIGNED, CLOSED, requester",
            "ASSIGNED, ASSIGNED, assignee",
            "ASSIGNED, CLOSED, assignee",
            "CLOSED, ASSIGNED, assignee"})
    void relatedCaller_illegalTransitionIsConflict(TicketStatus from, TicketStatus to, String who) {
        Long id = ticketIn(from);

        assertRejectedUnchanged(id, to, related(who), ErrorCode.INVALID_STATUS_TRANSITION);
    }

    /** 重開期限在權限之後檢查：身分不符得到 403，負責工程師才得到逾期。 */
    @Test
    void expiredReopen_checksPermissionFirst() {
        Long id = ticketIn(TicketStatus.RESOLVED);
        jdbcTemplate.update("UPDATE status_transitions SET changed_at = ? WHERE ticket_id = ?",
                BusinessTimeZone.now().minusHours(169), id);

        assertRejectedUnchanged(id, TicketStatus.ASSIGNED, related("requester"), ErrorCode.FORBIDDEN);
        assertRejectedUnchanged(id, TicketStatus.ASSIGNED, related("assignee"),
                ErrorCode.REOPEN_WINDOW_EXPIRED);
    }

    /** 資料不一致的檢查同樣在權限之後。 */
    @Test
    void dataInconsistency_checksPermissionFirst() {
        Long id = ticketIn(TicketStatus.PENDING);
        jdbcTemplate.update("DELETE FROM pause_histories WHERE ticket_id = ?", id);

        assertRejectedUnchanged(id, TicketStatus.ASSIGNED, related("requester"), ErrorCode.FORBIDDEN);
        assertRejectedUnchanged(id, TicketStatus.ASSIGNED, caller(OTHER_USER, "ADMIN", null),
                ErrorCode.FORBIDDEN);
        assertThatThrownBy(() -> service.transitionByUser(id, TicketStatus.ASSIGNED, null, related("assignee")))
                .isInstanceOf(TicketDataInconsistencyException.class);
    }

    // ---- 輔助方法 ----

    private static TicketCaller caller(String userId, String role, Long engineerId) {
        return new TicketCaller(userId, "user-" + role, Set.of(role), engineerId);
    }

    /** requester：只是開單人的員工；assignee：只是負責工程師。 */
    private static TicketCaller related(String who) {
        return who.equals("requester")
                ? caller(REQUESTER, "EMPLOYEE", null)
                : caller(OTHER_USER, "ENGINEER", ASSIGNEE);
    }

    private void assertMisconfigured(Long id, TicketStatus to, TicketCaller caller) {
        BusinessException ex = assertRejectedUnchanged(id, to, caller, ErrorCode.FORBIDDEN);
        assertThat(ex.getMessage()).isEqualTo(MISCONFIGURED_MESSAGE);
    }

    private void assertUnrelated(Long id, TicketStatus to, TicketCaller caller) {
        BusinessException ex = assertRejectedUnchanged(id, to, caller, ErrorCode.FORBIDDEN);
        // 固定訊息：不含狀態、開單人或負責人
        assertThat(ex.getMessage()).isEqualTo(UNRELATED_MESSAGE);
    }

    /** 被拒絕的轉移不得改動工單（含 version、updated_at、SLA 欄位）、轉移歷程與停表歷程。 */
    private BusinessException assertRejectedUnchanged(Long id, TicketStatus to, TicketCaller caller,
                                                      ErrorCode expected) {
        List<Object> before = snapshot(id);

        BusinessException ex = rejection(id, to, caller);

        assertThat(ex.getErrorCode()).isEqualTo(expected);
        assertThat(snapshot(id)).isEqualTo(before);
        return ex;
    }

    private BusinessException rejection(Long id, TicketStatus to, TicketCaller caller) {
        BusinessException ex = catchThrowableOfType(
                () -> service.transitionByUser(id, to, "原因", caller), BusinessException.class);
        assertThat(ex).isNotNull();
        return ex;
    }

    private List<Object> snapshot(Long id) {
        return List.of(
                jdbcTemplate.queryForList("SELECT * FROM tickets WHERE id = ?", id),
                jdbcTemplate.queryForList(
                        "SELECT * FROM status_transitions WHERE ticket_id = ? ORDER BY id", id),
                jdbcTemplate.queryForList(
                        "SELECT * FROM pause_histories WHERE ticket_id = ? ORDER BY id", id));
    }

    /** OPEN 刻意也填入 assignee_id，確認即使是負責工程師也不能經 API 執行 OPEN -> ASSIGNED。 */
    private Long ticketIn(TicketStatus status) {
        LocalDateTime now = BusinessTimeZone.now();
        Ticket ticket = new Ticket();
        ticket.setTitle("權限測試工單");
        ticket.setPriority(Priority.P2);
        ticket.setStatus(status);
        ticket.setRequesterId(REQUESTER);
        ticket.setAssigneeId(ASSIGNEE);
        ticket.setCreatedAt(now.minusHours(2));
        Long id = ticketRepository.save(ticket).getId();
        if (status == TicketStatus.RESOLVED) {
            StatusTransition history = new StatusTransition();
            history.setTicket(ticketRepository.getReferenceById(id));
            history.setFromStatus(TicketStatus.ASSIGNED);
            history.setToStatus(TicketStatus.RESOLVED);
            history.setChangedBy("seed");
            history.setChangedAt(now.minusHours(1));
            statusTransitionRepository.save(history);
        }
        if (status == TicketStatus.PENDING) {
            PauseHistory pause = new PauseHistory();
            pause.setTicket(ticketRepository.getReferenceById(id));
            pause.setEnteredAt(now.minusHours(1));
            pauseHistoryRepository.save(pause);
        }
        return id;
    }

    private Ticket reload(Long id) {
        return ticketRepository.findById(id).orElseThrow();
    }

    private List<StatusTransition> histories(Long ticketId) {
        return statusTransitionRepository.findByTicketIdOrderByChangedAtAsc(ticketId);
    }
}

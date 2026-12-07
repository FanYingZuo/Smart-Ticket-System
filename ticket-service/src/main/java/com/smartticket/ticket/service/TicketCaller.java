package com.smartticket.ticket.service;

import com.smartticket.ticket.entity.Ticket;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;

import java.util.Objects;
import java.util.Set;

/**
 * 經 API 操作本服務（工單、臨時停班）的使用者，內容全部來自 access token（architecture.md 4.1）。
 * 系統動作不是使用者，不以本型別表示。
 *
 * @param userId     Token 的 sub；缺少時為 null，不是任何工單的開單人
 * @param username   操作者名稱，寫入轉移歷程（architecture.md 9.3）
 * @param roles      Token 內的角色
 * @param engineerId Token 的 engineer_id；缺少或不是正整數時為 null
 */
public record TicketCaller(String userId, String username, Set<String> roles, Long engineerId) {

    private static final String ENGINEER_ROLE = "ENGINEER";
    private static final String ADMIN_ROLE = "ADMIN";

    /** 業務角色；roles 內的其他值（Keycloak 內建角色）不屬於業務角色。 */
    private static final Set<String> BUSINESS_ROLES = Set.of("EMPLOYEE", ENGINEER_ROLE, ADMIN_ROLE);

    public TicketCaller {
        Objects.requireNonNull(username, "username");
        roles = Set.copyOf(roles);
    }

    /**
     * 帶兩個以上業務角色視為帳號設定錯誤；沒有業務角色不在此拒絕。
     * 每個業務 API 都須在查詢任何資料之前呼叫。
     *
     * @throws BusinessException FORBIDDEN
     */
    void requireAtMostOneBusinessRole() {
        if (roles.stream().filter(BUSINESS_ROLES::contains).count() > 1) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "帳號角色設定錯誤，請聯絡系統管理員");
        }
    }

    /**
     * 限管理者的操作：業務角色須只有 ADMIN。須在查詢任何資料之前呼叫。
     *
     * @throws BusinessException FORBIDDEN
     */
    void requireAdmin() {
        requireAtMostOneBusinessRole();
        if (!roles.contains(ADMIN_ROLE)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只有管理者可以執行此操作");
        }
    }

    /** 具 ADMIN 角色；多業務角色須另以 requireAtMostOneBusinessRole 擋下。 */
    boolean isAdmin() {
        return roles.contains(ADMIN_ROLE);
    }

    /** 具 ENGINEER 或 ADMIN 角色；多業務角色須另以 requireAtMostOneBusinessRole 擋下。 */
    boolean isEngineerOrAdmin() {
        return roles.contains(ENGINEER_ROLE) || isAdmin();
    }

    /** 開單人：sub 等於工單的 requester_id，與角色無關。 */
    boolean isRequesterOf(Ticket ticket) {
        return userId != null && userId.equals(ticket.getRequesterId());
    }

    /** 負責工程師：具 ENGINEER 角色，且 engineer_id 等於工單的 assignee_id。 */
    boolean isAssignedEngineerOf(Ticket ticket) {
        return roles.contains(ENGINEER_ROLE)
                && engineerId != null
                && engineerId.equals(ticket.getAssigneeId());
    }
}

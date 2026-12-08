package com.smartticket.dashboard.security;

import com.smartticket.dashboard.exception.BusinessException;
import com.smartticket.dashboard.exception.ErrorCode;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 呼叫者的角色（architecture.md 4.1）。本服務的讀取 API 只限 ADMIN；
 * 業務角色（EMPLOYEE、ENGINEER、ADMIN）同時持有兩個以上時一律視為設定錯誤，拒絕存取（與 ticket-service 相同）。
 */
public record DashboardCaller(Set<String> roles) {

    private static final String REALM_ACCESS_CLAIM = "realm_access";
    private static final String ROLES_KEY = "roles";
    private static final String ADMIN_ROLE = "ADMIN";
    private static final Set<String> BUSINESS_ROLES = Set.of("EMPLOYEE", "ENGINEER", ADMIN_ROLE);

    public DashboardCaller {
        roles = Set.copyOf(roles);
    }

    /** 從通過驗證的 access token 取出角色；格式不符時視為沒有角色，由權限檢查回 403。 */
    public static DashboardCaller from(Jwt jwt) {
        return new DashboardCaller(realmRoles(jwt.getClaims().get(REALM_ACCESS_CLAIM)));
    }

    /**
     * 限管理者：業務角色須只有 ADMIN。
     *
     * @throws BusinessException FORBIDDEN
     */
    public void requireAdmin() {
        long businessRoles = roles.stream().filter(BUSINESS_ROLES::contains).count();
        if (!roles.contains(ADMIN_ROLE) || businessRoles != 1) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只有管理者可以執行此操作");
        }
    }

    private static Set<String> realmRoles(Object claim) {
        if (claim instanceof Map<?, ?> realmAccess
                && realmAccess.get(ROLES_KEY) instanceof Collection<?> roles) {
            return roles.stream()
                    .filter(String.class::isInstance)
                    .map(String.class::cast)
                    .collect(Collectors.toUnmodifiableSet());
        }
        return Set.of();
    }
}

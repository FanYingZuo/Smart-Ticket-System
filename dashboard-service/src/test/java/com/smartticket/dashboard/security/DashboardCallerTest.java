package com.smartticket.dashboard.security;

import com.smartticket.dashboard.exception.BusinessException;
import com.smartticket.dashboard.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 統計 API 的角色規則（architecture.md 4.1、9.5）：只限 ADMIN，多業務角色視為設定錯誤。 */
class DashboardCallerTest {

    @Test
    void adminAlone_isAllowed() {
        assertThatCode(() -> new DashboardCaller(Set.of("ADMIN")).requireAdmin()).doesNotThrowAnyException();
    }

    @Test
    void adminWithNonBusinessRole_isAllowed() {
        assertThatCode(() -> new DashboardCaller(Set.of("ADMIN", "offline_access")).requireAdmin())
                .doesNotThrowAnyException();
    }

    @Test
    void employeeEngineerOrNoRole_isForbidden() {
        assertForbidden(Set.of("EMPLOYEE"));
        assertForbidden(Set.of("ENGINEER"));
        assertForbidden(Set.of("offline_access"));
        assertForbidden(Set.of());
    }

    @Test
    void adminWithAnotherBusinessRole_isForbidden() {
        assertForbidden(Set.of("ADMIN", "ENGINEER"));
        assertForbidden(Set.of("ADMIN", "EMPLOYEE"));
    }

    @Test
    void fromJwt_readsRealmRolesAndIgnoresMalformedClaim() {
        Jwt admin = jwt(Map.of("roles", List.of("ADMIN", 7)));
        Jwt malformed = jwt("not-a-map");

        assertThat(DashboardCaller.from(admin).roles()).containsExactly("ADMIN");
        assertThat(DashboardCaller.from(malformed).roles()).isEmpty();
    }

    private static void assertForbidden(Set<String> roles) {
        assertThatThrownBy(() -> new DashboardCaller(roles).requireAdmin())
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    private static Jwt jwt(Object realmAccess) {
        Instant now = Instant.now();
        return new Jwt("token", now, now.plusSeconds(60), Map.of("alg", "RS256"),
                Map.of("realm_access", realmAccess));
    }
}

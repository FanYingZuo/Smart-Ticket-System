package com.smartticket.ticket.security;

import com.smartticket.ticket.service.TicketCaller;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;

import java.math.BigInteger;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 從通過驗證的 access token 取出呼叫者資料（architecture.md 4.1）。
 * sub、角色、engineer_id 缺少或格式不符時一律視為沒有，由權限檢查回 403，不丟例外。
 */
public final class JwtTicketCaller {

    private static final String REALM_ACCESS_CLAIM = "realm_access";
    private static final String ROLES_KEY = "roles";
    private static final String ENGINEER_ID_CLAIM = "engineer_id";

    private JwtTicketCaller() {
    }

    public static TicketCaller from(Jwt jwt) {
        return new TicketCaller(
                userId(jwt.getClaims().get(JwtClaimNames.SUB)),
                // JwtDecoder 已保證此 claim 為非空白字串
                jwt.getClaimAsString(SecurityConfig.USERNAME_CLAIM),
                realmRoles(jwt.getClaims().get(REALM_ACCESS_CLAIM)),
                engineerId(jwt.getClaims().get(ENGINEER_ID_CLAIM)));
    }

    private static String userId(Object claim) {
        return claim instanceof String value && !value.isBlank() ? value : null;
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

    /** 只接受 long 範圍內的正整數；字串、小數與超出範圍的數值都不接受，避免轉型時被截斷成別人的 ID。 */
    private static Long engineerId(Object claim) {
        long value;
        if (claim instanceof Long || claim instanceof Integer) {
            value = ((Number) claim).longValue();
        } else if (claim instanceof BigInteger big && big.bitLength() < Long.SIZE) {
            value = big.longValue();
        } else {
            return null;
        }
        return value > 0 ? value : null;
    }
}

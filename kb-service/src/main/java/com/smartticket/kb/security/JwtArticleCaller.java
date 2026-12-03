package com.smartticket.kb.security;

import com.smartticket.kb.service.ArticleCaller;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 從通過驗證的 access token 取出角色（architecture.md 4.1）。
 * 角色缺少或格式不符時視為沒有，由權限檢查回 403，不丟例外。
 */
public final class JwtArticleCaller {

    private static final String REALM_ACCESS_CLAIM = "realm_access";
    private static final String ROLES_KEY = "roles";

    private JwtArticleCaller() {
    }

    public static ArticleCaller from(Jwt jwt) {
        return new ArticleCaller(realmRoles(jwt.getClaims().get(REALM_ACCESS_CLAIM)));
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

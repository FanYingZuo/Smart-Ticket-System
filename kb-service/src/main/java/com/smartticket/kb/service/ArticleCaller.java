package com.smartticket.kb.service;

import com.smartticket.kb.exception.BusinessException;
import com.smartticket.kb.exception.ErrorCode;

import java.util.Set;

/**
 * 經 API 操作知識庫的使用者，內容全部來自 access token（architecture.md 4.1）。
 *
 * @param roles Token 內的角色
 */
public record ArticleCaller(Set<String> roles) {

    private static final String EMPLOYEE_ROLE = "EMPLOYEE";
    private static final String ENGINEER_ROLE = "ENGINEER";
    private static final String ADMIN_ROLE = "ADMIN";

    /** 業務角色；roles 內的其他值（Keycloak 內建角色）不屬於業務角色。 */
    private static final Set<String> BUSINESS_ROLES = Set.of(EMPLOYEE_ROLE, ENGINEER_ROLE, ADMIN_ROLE);

    public ArticleCaller {
        roles = Set.copyOf(roles);
    }

    /** 查詢：任一業務角色。 */
    void requireReader() {
        requireOneOf(BUSINESS_ROLES);
    }

    /** 新增、修改：ENGINEER、ADMIN。 */
    void requireEditor() {
        requireOneOf(Set.of(ENGINEER_ROLE, ADMIN_ROLE));
    }

    /** 刪除：只限 ADMIN。 */
    void requireAdmin() {
        requireOneOf(Set.of(ADMIN_ROLE));
    }

    /**
     * 帶兩個以上業務角色視為帳號設定錯誤，不論操作一律拒絕；沒有業務角色者不具任何文章權限。
     *
     * @throws BusinessException FORBIDDEN
     */
    private void requireOneOf(Set<String> allowed) {
        if (roles.stream().filter(BUSINESS_ROLES::contains).count() > 1) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "帳號角色設定錯誤，請聯絡系統管理員");
        }
        if (roles.stream().noneMatch(allowed::contains)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "沒有權限執行此操作");
        }
    }
}

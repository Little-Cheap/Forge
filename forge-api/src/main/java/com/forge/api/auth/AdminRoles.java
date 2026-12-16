package com.forge.api.auth;

import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;

/** 控制面管理员接口的角色校验：默认拒绝，越权统一 403。 */
public final class AdminRoles {

    private AdminRoles() {
    }

    public static void requireTenantAdmin(TenantContext context) {
        if (!isTenantAdmin(context)) {
            throw ForgeException.forbidden("需要租户所有者或租户管理员角色");
        }
    }

    public static void requireAuditReader(TenantContext context) {
        if (!isTenantAdmin(context) && !context.hasRole("auditor")) {
            throw ForgeException.forbidden("需要租户管理员或审计员角色才能查看审计日志");
        }
    }

    public static boolean isTenantAdmin(TenantContext context) {
        return context.hasRole("tenant_owner") || context.hasRole("tenant_admin");
    }
}

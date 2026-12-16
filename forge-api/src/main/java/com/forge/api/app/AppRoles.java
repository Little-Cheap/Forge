package com.forge.api.app;

import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;

/** 应用平台角色约束：读写分离，写操作仅租户管理员与 Agent 开发者。 */
final class AppRoles {

    private AppRoles() {
    }

    static void requireManage(TenantContext context) {
        if (!canManage(context)) {
            throw ForgeException.forbidden("需要租户管理员或 Agent 开发者角色才能管理应用");
        }
    }

    static boolean canManage(TenantContext context) {
        return context.hasRole("tenant_admin")
                || context.hasRole("tenant_owner")
                || context.hasRole("agent_developer");
    }

    static boolean isAdmin(TenantContext context) {
        return context.hasRole("tenant_admin") || context.hasRole("tenant_owner");
    }
}

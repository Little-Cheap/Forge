package com.forge.api.agent;

import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;

/** Agent / Team 管理角色：写操作仅租户管理员、租户所有者与 Agent 开发者。 */
public final class AgentRoles {

    private AgentRoles() {
    }

    public static void requireManage(TenantContext context) {
        if (!canManage(context)) {
            throw ForgeException.forbidden("需要租户管理员或 Agent 开发者角色才能管理 Agent 与团队");
        }
    }

    public static boolean canManage(TenantContext context) {
        return context.hasRole("tenant_admin") || context.hasRole("tenant_owner")
                || context.hasRole("agent_developer");
    }
}

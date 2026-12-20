package com.forge.runtime.security;

import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;

/** 知识库写操作的角色校验：查看不受限，写操作需要租户管理员或 Agent 开发者。 */
public final class RoleGuard {

    private RoleGuard() {
    }

    public static void requireKnowledgeAdmin(TenantContext context) {
        if (!context.hasRole("tenant_owner") && !context.hasRole("tenant_admin")
                && !context.hasRole("agent_developer")) {
            throw ForgeException.forbidden("需要租户管理员或 Agent 开发者角色才能修改知识库");
        }
    }
}

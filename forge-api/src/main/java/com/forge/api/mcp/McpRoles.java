package com.forge.api.mcp;

import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;

/** MCP/工具治理管理权限：租户管理员、租户所有者与 tool_admin。 */
public final class McpRoles {

    private McpRoles() {
    }

    public static void requireManage(TenantContext context) {
        if (!canManage(context)) {
            throw ForgeException.forbidden("需要 tenant_admin、tenant_owner 或 tool_admin 角色");
        }
    }

    public static boolean canManage(TenantContext context) {
        return context.hasRole("tenant_admin") || context.hasRole("tenant_owner")
                || context.hasRole("tool_admin");
    }

    public static boolean canApprove(TenantContext context) {
        return context.hasRole("tenant_admin") || context.hasRole("tenant_owner")
                || context.hasRole("tool_admin") || context.hasRole("operator")
                || context.hasRole("approver");
    }
}

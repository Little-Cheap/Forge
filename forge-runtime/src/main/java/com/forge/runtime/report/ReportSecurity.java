package com.forge.runtime.report;

import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import java.util.Set;

/** 报表与看板权限：查看给主管/坐席/管理员；定时任务配置仅租户管理员。 */
public final class ReportSecurity {

    private static final Set<String> VIEW_ROLES = Set.of("tenant_admin", "tenant_owner", "operator",
            "service_agent", "service_supervisor");
    private static final Set<String> ADMIN_ROLES = Set.of("tenant_admin", "tenant_owner");

    private ReportSecurity() {
    }

    public static void requireViewer(TenantContext tenant) {
        if (tenant == null || tenant.roles().stream().noneMatch(VIEW_ROLES::contains)) {
            throw ForgeException.forbidden("需要客服主管、坐席或租户管理员角色才能查看报表与看板");
        }
    }

    public static void requireAdmin(TenantContext tenant) {
        if (tenant == null || tenant.roles().stream().noneMatch(ADMIN_ROLES::contains)) {
            throw ForgeException.forbidden("需要租户管理员角色才能管理定时报表");
        }
    }
}

package com.forge.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.forge.common.error.ForgeException;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 管理员接口角色校验：tenant_owner/tenant_admin 允许，member/service_agent 等一律 403。 */
class AdminRolesTest {

    @Test
    void tenantAdminEndpointsAllowOwnerAndAdminOnly() {
        assertThatCode(() -> AdminRoles.requireTenantAdmin(context("tenant_owner"))).doesNotThrowAnyException();
        assertThatCode(() -> AdminRoles.requireTenantAdmin(context("tenant_admin"))).doesNotThrowAnyException();

        for (String role : new String[]{"member", "service_agent", "operator", "agent_developer", "auditor"}) {
            assertThatThrownBy(() -> AdminRoles.requireTenantAdmin(context(role)))
                    .isInstanceOf(ForgeException.class)
                    .satisfies(ex -> assertThat(((ForgeException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        }
        assertThatThrownBy(() -> AdminRoles.requireTenantAdmin(context()))
                .isInstanceOf(ForgeException.class);
    }

    @Test
    void auditReaderAllowsAdminAndAuditorOnly() {
        assertThatCode(() -> AdminRoles.requireAuditReader(context("tenant_owner"))).doesNotThrowAnyException();
        assertThatCode(() -> AdminRoles.requireAuditReader(context("tenant_admin"))).doesNotThrowAnyException();
        assertThatCode(() -> AdminRoles.requireAuditReader(context("auditor"))).doesNotThrowAnyException();

        for (String role : new String[]{"member", "service_agent", "operator"}) {
            assertThatThrownBy(() -> AdminRoles.requireAuditReader(context(role)))
                    .isInstanceOf(ForgeException.class)
                    .satisfies(ex -> assertThat(((ForgeException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        }
    }

    private static TenantContext context(String... roles) {
        return new TenantContext(UUID.randomUUID(), UUID.randomUUID(), null, Set.of(roles), Set.of(),
                IsolationLevel.L0, "trace");
    }
}

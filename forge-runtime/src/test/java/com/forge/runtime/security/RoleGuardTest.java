package com.forge.runtime.security;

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

/** 运行时知识库写权限：管理员/所有者/Agent 开发者可写，member 与 service_agent 不可写。 */
class RoleGuardTest {

    @Test
    void knowledgeWriteRequiresAdminOrAgentDeveloper() {
        for (String role : new String[]{"tenant_owner", "tenant_admin", "agent_developer"}) {
            assertThatCode(() -> RoleGuard.requireKnowledgeAdmin(context(role))).doesNotThrowAnyException();
        }
        for (String role : new String[]{"member", "service_agent", "operator", "auditor"}) {
            assertThatThrownBy(() -> RoleGuard.requireKnowledgeAdmin(context(role)))
                    .isInstanceOf(ForgeException.class)
                    .satisfies(ex -> assertThat(((ForgeException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        }
    }

    private static TenantContext context(String role) {
        return new TenantContext(UUID.randomUUID(), UUID.randomUUID(), null, Set.of(role), Set.of(),
                IsolationLevel.L0, "trace");
    }
}

package com.forge.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.forge.common.config.ForgeProperties;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.audit.AuditEventCommand;
import com.forge.spi.audit.AuditSink;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 认证审计：覆盖登录成功/失败、登出、越权，且不写入密码或令牌。 */
class AuthAuditServiceTest {

    private static final UUID TENANT_ID = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    private static final UUID USER_ID = UUID.fromString("018f0000-0000-7000-8000-000000000103");

    private final List<AuditEventCommand> events = new ArrayList<>();
    private AuthAuditService service;
    private TenantContext context;

    @BeforeEach
    void setUp() {
        AuditSink sink = mock(AuditSink.class);
        doAnswer(invocation -> {
            events.addAll(invocation.getArgument(0));
            return null;
        }).when(sink).write(anyList());
        ForgeProperties properties = new ForgeProperties("local", "forge-api",
                new ForgeProperties.Auth(ForgeProperties.Auth.Mode.local),
                new ForgeProperties.Tenancy(TENANT_ID, USER_ID, "demo", List.of("member")),
                new ForgeProperties.Internal("token"),
                new ForgeProperties.Audit(true, 200),
                new ForgeProperties.Gateway("http://localhost:8083", 3000),
                new ForgeProperties.Mcp("", 5, 30, 60, true));
        service = new AuthAuditService(sink, properties);
        context = new TenantContext(TENANT_ID, USER_ID, UUID.randomUUID().toString(), Set.of("member"),
                Set.of(), IsolationLevel.L0, "trace-1", "演示员工", "employee@demo.local", "local");
    }

    @AfterEach
    void clearContext() {
        TenantContextHolder.clear();
    }

    @Test
    void recordsLoginSuccessAndLogout() {
        service.loginSucceeded(context, "local");
        service.logout(context);

        assertThat(events).hasSize(2);
        AuditEventCommand login = events.get(0);
        assertThat(login.action()).isEqualTo("auth.login");
        assertThat(login.result()).isEqualTo("success");
        assertThat(login.tenantId()).isEqualTo(TENANT_ID);
        assertThat(login.actorId()).isEqualTo(USER_ID.toString());
        assertThat(login.detail()).containsEntry("method", "local");

        AuditEventCommand logout = events.get(1);
        assertThat(logout.action()).isEqualTo("auth.logout");
        assertThat(logout.resourceId()).isEqualTo(context.sessionId());
        assertThat(logout.result()).isEqualTo("success");
    }

    @Test
    void recordsFailedLoginWithoutRawEmailOrSecrets() {
        TenantContext anonymous = new TenantContext(TENANT_ID, null, null, Set.of(), Set.of(),
                IsolationLevel.L0, "trace-2");

        service.loginFailed(anonymous, "zhang@example.com", "INVALID_CREDENTIALS");

        assertThat(events).hasSize(1);
        AuditEventCommand event = events.get(0);
        assertThat(event.action()).isEqualTo("auth.login.failed");
        assertThat(event.result()).isEqualTo("denied");
        assertThat(event.reason()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(event.actorId()).isEqualTo("anonymous");
        Map<String, Object> detail = event.detail();
        assertThat(detail).containsEntry("email", "z***@example.com");
        assertThat(detail.values().toString()).doesNotContain("zhang@example.com", "password", "token");
    }

    @Test
    void recordsDeniedAttemptWithPath() {
        service.denied(context, "/api/v1/tenants/123", "FORBIDDEN");

        assertThat(events).hasSize(1);
        AuditEventCommand event = events.get(0);
        assertThat(event.action()).isEqualTo("authz.denied");
        assertThat(event.resourceId()).isEqualTo("/api/v1/tenants/123");
        assertThat(event.result()).isEqualTo("denied");
        assertThat(event.actorId()).isEqualTo(USER_ID.toString());
        assertThat(event.detail()).containsEntry("path", "/api/v1/tenants/123");
    }
}

package com.forge.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContextHolder;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/** 内部接口只认内部令牌与显式租户头；用户请求头伪造的 X-Forge-* 不会在这里被信任。 */
class InternalTokenInterceptorTest {

    private static final UUID TENANT_ID = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    private static final UUID USER_ID = UUID.fromString("018f0000-0000-7000-8000-000000000101");

    private final ForgeProperties properties = new ForgeProperties("local", "forge-api",
            new ForgeProperties.Auth(ForgeProperties.Auth.Mode.local),
            new ForgeProperties.Tenancy(TENANT_ID, USER_ID, "demo", List.of("member")),
            new ForgeProperties.Internal("internal-secret"),
            new ForgeProperties.Audit(true, 200),
            new ForgeProperties.Gateway("http://localhost:8083", 3000),
            new ForgeProperties.Mcp("", 5, 30, 60, true));
    private final HandlerInterceptor interceptor = new WebConfig(properties).internalTokenInterceptor();

    @AfterEach
    void clearContext() {
        TenantContextHolder.clear();
    }

    @Test
    void rejectsMissingOrWrongInternalToken() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/internal/v1/members");
        request.addHeader("X-Forge-Tenant", TENANT_ID.toString());
        ForgeException missing = catchForge(() -> preHandle(request));
        assertThat(missing.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);

        request.addHeader(WebConfig.INTERNAL_TOKEN_HEADER, "wrong-token");
        ForgeException wrong = catchForge(() -> preHandle(request));
        assertThat(wrong.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void requiresValidTenantAndUserHeaders() {
        MockHttpServletRequest missingTenant = new MockHttpServletRequest("GET", "/internal/v1/members");
        missingTenant.addHeader(WebConfig.INTERNAL_TOKEN_HEADER, "internal-secret");
        assertThat(catchForge(() -> preHandle(missingTenant)).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);

        MockHttpServletRequest badTenant = new MockHttpServletRequest("GET", "/internal/v1/members");
        badTenant.addHeader(WebConfig.INTERNAL_TOKEN_HEADER, "internal-secret");
        badTenant.addHeader("X-Forge-Tenant", "not-a-uuid");
        assertThat(catchForge(() -> preHandle(badTenant)).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);

        MockHttpServletRequest badUser = new MockHttpServletRequest("GET", "/internal/v1/members");
        badUser.addHeader(WebConfig.INTERNAL_TOKEN_HEADER, "internal-secret");
        badUser.addHeader("X-Forge-Tenant", TENANT_ID.toString());
        badUser.addHeader("X-Forge-User", "not-a-uuid");
        assertThat(catchForge(() -> preHandle(badUser)).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void establishesScopedTenantContextForValidInternalCall() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/v1/audit/events");
        request.addHeader(WebConfig.INTERNAL_TOKEN_HEADER, "internal-secret");
        request.addHeader("X-Forge-Tenant", TENANT_ID.toString());
        request.addHeader("X-Forge-User", USER_ID.toString());
        request.addHeader("X-Forge-Roles", "tenant_admin, agent_developer");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, new Object());

        assertThat(allowed).isTrue();
        assertThat(TenantContextHolder.require().tenantId()).isEqualTo(TENANT_ID);
        assertThat(TenantContextHolder.require().userId()).isEqualTo(USER_ID);
        assertThat(TenantContextHolder.require().roles()).containsExactlyInAnyOrder("tenant_admin", "agent_developer");
        interceptor.afterCompletion(request, response, new Object(), null);
        assertThat(TenantContextHolder.current()).isNull();
    }

    private boolean preHandle(MockHttpServletRequest request) {
        try {
            return interceptor.preHandle(request, new MockHttpServletResponse(), new Object());
        } catch (Exception ex) {
            if (ex instanceof ForgeException forge) {
                throw forge;
            }
            throw new RuntimeException(ex);
        }
    }

    private static ForgeException catchForge(java.util.function.Supplier<Boolean> call) {
        try {
            call.get();
        } catch (ForgeException ex) {
            return ex;
        }
        throw new AssertionError("期望抛出 ForgeException");
    }
}

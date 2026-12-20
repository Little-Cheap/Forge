package com.forge.common.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import jakarta.servlet.http.Cookie;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * Servlet 层会话鉴权：401 未登录、403 CSRF、忽略伪造身份头、登出后会话失效。
 */
class SessionAuthServletFilterTest {

    private static final UUID TENANT_ID = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    private static final UUID USER_ID = UUID.fromString("018f0000-0000-7000-8000-000000000103");
    private static final String KEY = "filter-test-key";

    private final SessionTokenService tokenService =
            new SessionTokenService(KEY, "forge", "forge-platform", 60);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @AfterEach
    void clearContext() {
        TenantContextHolder.clear();
    }

    @Test
    void rejectsRequestWithoutSessionCookie() throws Exception {
        SessionAuthServletFilter filter = new SessionAuthServletFilter(tokenService, objectMapper);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void rejectsInvalidOrGarbageToken() throws Exception {
        SessionAuthServletFilter filter = new SessionAuthServletFilter(tokenService, objectMapper);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
        request.setCookies(new Cookie(AuthCookies.SESSION_COOKIE, "not-a-valid-jwt"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void acceptsValidSessionAndIgnoresForgedIdentityHeaders() throws Exception {
        String token = issueToken(Set.of("member"));
        SessionAuthServletFilter filter = new SessionAuthServletFilter(tokenService, objectMapper);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
        request.setCookies(new Cookie(AuthCookies.SESSION_COOKIE, token));
        request.addHeader("X-Forge-Tenant", "018f0000-0000-7000-8000-0000000000ff");
        request.addHeader("X-Forge-User", "018f0000-0000-7000-8000-000000000101");
        request.addHeader("X-Forge-Roles", "tenant_admin,tenant_owner");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<TenantContext> captured = new AtomicReference<>();
        AtomicReference<TenantContext> afterChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> captured.set(TenantContextHolder.require()));

        assertThat(response.getStatus()).isEqualTo(200);
        TenantContext context = captured.get();
        assertThat(context).isNotNull();
        assertThat(context.tenantId()).isEqualTo(TENANT_ID);
        assertThat(context.userId()).isEqualTo(USER_ID);
        assertThat(context.roles()).containsExactly("member");
        afterChain.set(TenantContextHolder.current());
        assertThat(afterChain.get()).isNull();
        assertThat(request.getAttribute(TenantContext.class.getName())).isEqualTo(context);
    }

    @Test
    void rejectsWriteWithoutCsrfTokenAndAuditsDeniedAttempt() throws Exception {
        String token = issueToken(Set.of("tenant_admin"));
        AtomicInteger denied = new AtomicInteger();
        SessionAuthServletFilter filter = new SessionAuthServletFilter(tokenService, objectMapper,
                principal -> true,
                (context, path) -> {
                    assertThat(context.tenantId()).isEqualTo(TENANT_ID);
                    assertThat(path).isEqualTo("/api/v1/feature-flags/x");
                    denied.incrementAndGet();
                });
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/v1/feature-flags/x");
        request.setCookies(new Cookie(AuthCookies.SESSION_COOKIE, token),
                new Cookie(AuthCookies.CSRF_COOKIE, "csrf-ok"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(chain.getRequest()).isNull();
        assertThat(denied.get()).isEqualTo(1);
    }

    @Test
    void rejectsWriteWithMismatchedCsrfAndAcceptsMatchingPair() throws Exception {
        String token = issueToken(Set.of("tenant_admin"));
        SessionAuthServletFilter filter = new SessionAuthServletFilter(tokenService, objectMapper);

        MockHttpServletRequest bad = new MockHttpServletRequest("POST", "/api/v1/agents");
        bad.setCookies(new Cookie(AuthCookies.SESSION_COOKIE, token),
                new Cookie(AuthCookies.CSRF_COOKIE, "csrf-a"));
        bad.addHeader(AuthCookies.CSRF_HEADER, "csrf-b");
        MockHttpServletResponse badResponse = new MockHttpServletResponse();
        MockFilterChain badChain = new MockFilterChain();
        filter.doFilter(bad, badResponse, badChain);
        assertThat(badResponse.getStatus()).isEqualTo(403);
        assertThat(badChain.getRequest()).isNull();

        MockHttpServletRequest good = new MockHttpServletRequest("POST", "/api/v1/agents");
        good.setCookies(new Cookie(AuthCookies.SESSION_COOKIE, token),
                new Cookie(AuthCookies.CSRF_COOKIE, "csrf-a"));
        good.addHeader(AuthCookies.CSRF_HEADER, "csrf-a");
        MockHttpServletResponse goodResponse = new MockHttpServletResponse();
        AtomicBoolean called = new AtomicBoolean(false);
        filter.doFilter(good, goodResponse, (req, res) -> called.set(true));
        assertThat(goodResponse.getStatus()).isEqualTo(200);
        assertThat(called).isTrue();
    }

    @Test
    void getRequestDoesNotRequireCsrf() throws Exception {
        String token = issueToken(Set.of("member"));
        SessionAuthServletFilter filter = new SessionAuthServletFilter(tokenService, objectMapper);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
        request.setCookies(new Cookie(AuthCookies.SESSION_COOKIE, token));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean called = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> called.set(true));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(called).isTrue();
    }

    @Test
    void rejectsRevokedSessionViaServerSideValidator() throws Exception {
        String token = issueToken(Set.of("member"));
        AtomicBoolean validatorSawContext = new AtomicBoolean(false);
        SessionAuthServletFilter filter = new SessionAuthServletFilter(tokenService, objectMapper,
                principal -> {
                    validatorSawContext.set(TenantContextHolder.current() != null);
                    assertThat(principal.sessionId()).isNotBlank();
                    return false;
                }, null);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
        request.setCookies(new Cookie(AuthCookies.SESSION_COOKIE, token));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(chain.getRequest()).isNull();
        assertThat(validatorSawContext.get()).isTrue();
        assertThat(TenantContextHolder.current()).isNull();
    }

    @Test
    void publicPathsAndInternalPathsBypassSessionFilter() throws Exception {
        SessionAuthServletFilter filter = new SessionAuthServletFilter(tokenService, objectMapper);
        for (String path : new String[]{"/api/v1/auth/config", "/api/v1/auth/local/login",
                "/api/v1/auth/oidc/authorize", "/actuator/health", "/internal/v1/members"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
            MockHttpServletResponse response = new MockHttpServletResponse();
            AtomicBoolean called = new AtomicBoolean(false);
            filter.doFilter(request, response, (req, res) -> called.set(true));
            assertThat(called).as(path).isTrue();
            assertThat(response.getStatus()).as(path).isEqualTo(200);
        }
    }

    private String issueToken(Set<String> roles) {
        return tokenService.issue(TENANT_ID, USER_ID, UUID.randomUUID().toString(), roles, Set.of(),
                "测试用户", "employee@demo.local", "local");
    }
}

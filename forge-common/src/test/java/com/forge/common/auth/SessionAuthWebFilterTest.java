package com.forge.common.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

/** WebFlux 层（runtime / channel-gateway）会话鉴权与 CSRF 校验。 */
class SessionAuthWebFilterTest {

    private static final UUID TENANT_ID = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    private static final UUID USER_ID = UUID.fromString("018f0000-0000-7000-8000-000000000101");

    private final SessionTokenService tokenService =
            new SessionTokenService("web-filter-test-key", "forge", "forge-platform", 60);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @AfterEach
    void clearContext() {
        TenantContextHolder.clear();
    }

    @Test
    void rejectsMissingAndInvalidSession() {
        SessionAuthWebFilter filter = new SessionAuthWebFilter(tokenService, objectMapper,
                Set.of("/internal/"), null);

        MockServerWebExchange missing = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/sessions").build());
        filter.filter(missing, exchange -> Mono.error(new AssertionError("不应进入业务链路"))).block();
        assertThat(missing.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        MockServerWebExchange invalid = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/sessions")
                .cookie(new HttpCookie(AuthCookies.SESSION_COOKIE, "bad-token")).build());
        filter.filter(invalid, exchange -> Mono.error(new AssertionError("不应进入业务链路"))).block();
        assertThat(invalid.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void acceptsValidCookieSessionAndSetsContext() {
        String token = issueToken(Set.of("member"));
        SessionAuthWebFilter filter = new SessionAuthWebFilter(tokenService, objectMapper,
                Set.of("/internal/"), null);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/sessions")
                .cookie(new HttpCookie(AuthCookies.SESSION_COOKIE, token))
                .header("X-Forge-Tenant", "018f0000-0000-7000-8000-0000000000ff")
                .header("X-Forge-Roles", "tenant_admin")
                .build());
        AtomicReference<TenantContext> captured = new AtomicReference<>();

        filter.filter(exchange, ex -> {
            captured.set(ex.getAttribute(TenantContext.class.getName()));
            return Mono.empty();
        }).block();

        assertThat(captured.get()).isNotNull();
        assertThat(captured.get().tenantId()).isEqualTo(TENANT_ID);
        assertThat(captured.get().roles()).containsExactly("member");
        assertThat(TenantContextHolder.current()).isNull();
    }

    @Test
    void rejectsWriteWithoutCsrfAndAudits() {
        String token = issueToken(Set.of("tenant_admin"));
        AtomicInteger denied = new AtomicInteger();
        SessionAuthWebFilter filter = new SessionAuthWebFilter(tokenService, objectMapper,
                Set.of("/internal/"), (context, path) -> denied.incrementAndGet());
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/v1/runs")
                .cookie(new HttpCookie(AuthCookies.SESSION_COOKIE, token))
                .cookie(new HttpCookie(AuthCookies.CSRF_COOKIE, "csrf-1"))
                .build());

        filter.filter(exchange, ex -> Mono.error(new AssertionError("不应进入业务链路"))).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(denied.get()).isEqualTo(1);
    }

    @Test
    void acceptsWriteWithMatchingCsrf() {
        String token = issueToken(Set.of("tenant_admin"));
        SessionAuthWebFilter filter = new SessionAuthWebFilter(tokenService, objectMapper,
                Set.of("/internal/"), null);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/v1/runs")
                .cookie(new HttpCookie(AuthCookies.SESSION_COOKIE, token))
                .cookie(new HttpCookie(AuthCookies.CSRF_COOKIE, "csrf-1"))
                .header(AuthCookies.CSRF_HEADER, "csrf-1")
                .build());
        AtomicInteger reached = new AtomicInteger();

        filter.filter(exchange, ex -> {
            reached.incrementAndGet();
            return Mono.empty();
        }).block();

        assertThat(reached.get()).isEqualTo(1);
    }

    @Test
    void allowsPublicAndInternalPathsWithoutSession() {
        SessionAuthWebFilter filter = new SessionAuthWebFilter(tokenService, objectMapper,
                Set.of("/internal/"), null);
        for (String path : new String[]{"/internal/v1/reports/schedules:run-due", "/channels/feishu/callback",
                "/actuator/health"}) {
            MockServerWebExchange exchange =
                    MockServerWebExchange.from(MockServerHttpRequest.post(path).build());
            AtomicInteger reached = new AtomicInteger();
            filter.filter(exchange, ex -> {
                reached.incrementAndGet();
                return Mono.empty();
            }).block();
            assertThat(reached.get()).as(path).isEqualTo(1);
        }
    }

    private String issueToken(Set<String> roles) {
        return tokenService.issue(TENANT_ID, USER_ID, UUID.randomUUID().toString(), roles, Set.of(),
                "测试用户", "admin@demo.local", "local");
    }
}

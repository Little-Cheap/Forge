package com.forge.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.forge.common.auth.AuthCookies;
import com.forge.common.auth.SessionPrincipal;
import com.forge.common.config.ForgeProperties;
import com.forge.contracts.identity.AuthConfigView;
import com.forge.contracts.identity.LocalLoginRequest;
import com.forge.contracts.identity.MeResponse;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 认证入口的 Cookie 安全属性、OIDC state 绑定与登出清理。 */
class AuthControllerTest {

    private static final UUID TENANT_ID = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    private static final UUID USER_ID = UUID.fromString("018f0000-0000-7000-8000-000000000103");
    private static final String CONSOLE = "http://localhost:5173";

    private AuthService authService;
    private CurrentIdentityService identityService;
    private AuthController controller;
    private AuthService.IssuedSession issued;
    private MeResponse me;

    @BeforeEach
    void setUp() {
        authService = mock(AuthService.class);
        identityService = mock(CurrentIdentityService.class);
        controller = new AuthController(authService, identityService, properties(false));
        SessionPrincipal principal = new SessionPrincipal(TENANT_ID, USER_ID, "sid-1", Set.of("member"),
                Set.of(), "演示员工", "employee@demo.local", "local", Instant.now().plusSeconds(600));
        issued = new AuthService.IssuedSession(principal, "token-abc", "csrf-xyz");
        me = new MeResponse(TENANT_ID, "demo", "演示租户", USER_ID, "演示员工", "employee@demo.local",
                Set.of("member"), Set.of(), "local", "local", "local");
    }

    @Test
    void configReturnsPublicView() {
        AuthConfigView view = new AuthConfigView("local", "local", true, false, "企业 SSO", "demo");
        when(authService.config()).thenReturn(view);

        assertThat(controller.config()).isEqualTo(view);
    }

    @Test
    void localLoginSetsHttpOnlySessionCookieAndReadableCsrfCookie() {
        when(authService.loginLocal(eq(new LocalLoginRequest("demo", "employee@demo.local", "Forge@12345")),
                any())).thenReturn(issued);
        when(identityService.current(any())).thenReturn(me);
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        MeResponse result = controller.loginLocal(
                new LocalLoginRequest("demo", "employee@demo.local", "Forge@12345"), request, response);

        assertThat(result).isEqualTo(me);
        List<String> cookies = List.copyOf(response.getHeaders("Set-Cookie"));
        assertThat(cookies).anySatisfy(cookie -> {
            assertThat(cookie).startsWith("forge_session=token-abc; Path=/; Max-Age=");
            assertThat(cookie).contains("SameSite=Lax").contains("HttpOnly").doesNotContain("Secure");
        });
        assertThat(cookies).anySatisfy(cookie -> {
            assertThat(cookie).startsWith("forge_csrf=csrf-xyz; Path=/; Max-Age=");
            assertThat(cookie).contains("SameSite=Lax").doesNotContain("HttpOnly");
        });
    }

    @Test
    void logoutClearsSessionAndCsrfCookies() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie(AuthCookies.SESSION_COOKIE, "token-abc"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        ResponseEntity<Void> result = controller.logout(request, response);

        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(authService).logout(eq("token-abc"), any());
        List<String> cookies = List.copyOf(response.getHeaders("Set-Cookie"));
        assertThat(cookies).anyMatch(c -> c.startsWith("forge_session=; Path=/; Max-Age=0"));
        assertThat(cookies).anyMatch(c -> c.startsWith("forge_csrf=; Path=/; Max-Age=0"));
    }

    @Test
    void oidcAuthorizeBindsStateToHttpOnlyBrowserCookie() throws Exception {
        AuthController oidcController = new AuthController(authService, identityService, properties(true));
        when(authService.beginOidc("demo", "/runs"))
                .thenReturn(new AuthService.OidcStartResult("https://idp.example.com/authorize?x=1", "state-123"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        oidcController.authorize("demo", "/runs", new MockHttpServletRequest(), response);

        assertThat(response.getRedirectedUrl()).isEqualTo("https://idp.example.com/authorize?x=1");
        assertThat(response.getHeaders("Set-Cookie")).anySatisfy(cookie -> {
            assertThat(cookie).startsWith("forge_oidc_state=state-123; Path=/; Max-Age=600");
            assertThat(cookie).contains("SameSite=Lax").contains("HttpOnly");
        });
    }

    @Test
    void oidcCallbackRejectsStateWithoutMatchingBrowserCookie() throws Exception {
        AuthController oidcController = new AuthController(authService, identityService, properties(true));
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        oidcController.callback("code-1", "state-123", request, response);

        verify(authService, never()).handleOidcCallback(any(), any());
        assertThat(response.getRedirectedUrl()).startsWith(CONSOLE + "/login?error=");
        assertThat(response.getHeaders("Set-Cookie"))
                .anyMatch(cookie -> cookie.startsWith("forge_oidc_state=; Path=/; Max-Age=0"));
    }

    @Test
    void oidcCallbackWithMatchingStateSetsSessionAndClearsStateCookie() throws Exception {
        AuthController oidcController = new AuthController(authService, identityService, properties(true));
        when(authService.handleOidcCallback("code-1", "state-123"))
                .thenReturn(new AuthService.OidcCallbackResult(issued, "/runs"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie(AuthCookies.OIDC_STATE_COOKIE, "state-123"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        oidcController.callback("code-1", "state-123", request, response);

        assertThat(response.getRedirectedUrl()).isEqualTo(CONSOLE + "/runs");
        assertThat(response.getHeaders("Set-Cookie"))
                .anyMatch(cookie -> cookie.startsWith("forge_session=token-abc"))
                .anyMatch(cookie -> cookie.startsWith("forge_oidc_state=; Path=/; Max-Age=0"));
    }

    private static ForgeProperties properties(boolean oidcEnabled) {
        ForgeProperties.Oidc oidc = new ForgeProperties.Oidc(oidcEnabled,
                oidcEnabled ? "https://idp.example.com" : "", oidcEnabled ? "forge-console" : "",
                "", "http://localhost:8081/api/v1/auth/oidc/callback", "openid profile email", false, CONSOLE);
        ForgeProperties.Auth auth = new ForgeProperties.Auth(ForgeProperties.Auth.Mode.local, true,
                "forge", "forge-platform", "controller-test-key", 480, false, oidc);
        return new ForgeProperties("local", "forge-api", auth,
                new ForgeProperties.Tenancy(TENANT_ID, USER_ID, "demo", List.of("member")),
                new ForgeProperties.Internal("internal-test-token"),
                new ForgeProperties.Audit(true, 200),
                new ForgeProperties.Gateway("http://localhost:8083", 3000),
                new ForgeProperties.Mcp("", 5, 30, 60, true));
    }
}

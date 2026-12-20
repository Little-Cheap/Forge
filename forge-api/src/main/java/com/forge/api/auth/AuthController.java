package com.forge.api.auth;

import com.forge.common.auth.AuthCookies;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.web.RequestContextHolder;
import com.forge.contracts.identity.AuthConfigView;
import com.forge.contracts.identity.LocalLoginRequest;
import com.forge.contracts.identity.MeResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证入口：本地登录、OIDC 授权码登录、会话查询与登出。
 *
 * <p>会话 Cookie 为 HttpOnly + SameSite=Lax；CSRF 令牌使用独立可读 Cookie 双提交校验。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final AuthService authService;
    private final CurrentIdentityService identityService;
    private final ForgeProperties properties;

    public AuthController(AuthService authService, CurrentIdentityService identityService,
                          ForgeProperties properties) {
        this.authService = authService;
        this.identityService = identityService;
        this.properties = properties;
    }

    @GetMapping("/config")
    public AuthConfigView config() {
        return authService.config();
    }

    @GetMapping("/session")
    public MeResponse session() {
        TenantContext context = TenantContextHolder.require();
        return identityService.current(context);
    }

    @PostMapping("/local/login")
    public MeResponse loginLocal(@Valid @RequestBody LocalLoginRequest request,
                                 HttpServletRequest httpRequest, HttpServletResponse response) {
        AuthService.IssuedSession session = authService.loginLocal(request, httpRequest);
        writeCookies(response, session);
        return identity(session.principal());
    }

    @GetMapping("/oidc/authorize")
    public void authorize(@RequestParam(name = "tenant", required = false) String tenant,
                          @RequestParam(name = "redirect", required = false) String redirect,
                          HttpServletRequest request, HttpServletResponse response) throws IOException {
        String tenantCode = tenant == null || tenant.isBlank()
                ? properties.tenancy().defaultTenantCode() : tenant;
        try {
            AuthService.OidcStartResult start = authService.beginOidc(tenantCode, redirect);
            // 把 state 绑定到当前浏览器，回调必须同时带回该 Cookie，防止登录 CSRF。
            response.addHeader("Set-Cookie", AuthCookies.setCookie(AuthCookies.OIDC_STATE_COOKIE,
                    start.state(), 600, true, secureCookies()));
            response.sendRedirect(start.authorizationUrl());
        } catch (ForgeException ex) {
            response.sendRedirect(loginErrorUrl(ex.getMessage()));
        }
    }

    @GetMapping("/oidc/callback")
    public void callback(@RequestParam String code, @RequestParam String state,
                         HttpServletRequest request, HttpServletResponse response) throws IOException {
        String stateCookie = AuthCookies.findOidcState(request).orElse(null);
        if (!AuthCookies.csrfMatches(stateCookie, state)) {
            log.warn("OIDC 回调 state 与浏览器 Cookie 不匹配");
            response.addHeader("Set-Cookie", AuthCookies.clearCookie(AuthCookies.OIDC_STATE_COOKIE, secureCookies()));
            response.sendRedirect(loginErrorUrl("登录状态校验失败，请重新登录"));
            return;
        }
        try {
            AuthService.OidcCallbackResult result = authService.handleOidcCallback(code, state);
            writeCookies(response, result.session());
            response.addHeader("Set-Cookie", AuthCookies.clearCookie(AuthCookies.OIDC_STATE_COOKIE, secureCookies()));
            response.sendRedirect(consoleBaseUrl() + result.returnTo());
        } catch (ForgeException ex) {
            log.warn("OIDC 登录失败 code={} message={}", ex.getCode(), ex.getMessage());
            response.addHeader("Set-Cookie", AuthCookies.clearCookie(AuthCookies.OIDC_STATE_COOKIE, secureCookies()));
            response.sendRedirect(loginErrorUrl(ex.getMessage()));
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        authService.logout(AuthCookies.findSession(request).orElse(null), request);
        boolean secure = secureCookies();
        response.addHeader("Set-Cookie", AuthCookies.clearCookie(AuthCookies.SESSION_COOKIE, secure));
        response.addHeader("Set-Cookie", AuthCookies.clearCookie(AuthCookies.CSRF_COOKIE, secure));
        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

    private MeResponse identity(com.forge.common.auth.SessionPrincipal principal) {
        TenantContext context = principal.toTenantContext(RequestContextHolder.traceId());
        TenantContextHolder.set(context);
        try {
            return identityService.current(context);
        } finally {
            TenantContextHolder.clear();
        }
    }

    private void writeCookies(HttpServletResponse response, AuthService.IssuedSession session) {
        int maxAge = Math.max(60, properties.auth().sessionTtlMinutes() * 60);
        boolean secure = secureCookies();
        response.addHeader("Set-Cookie", AuthCookies.setCookie(AuthCookies.SESSION_COOKIE,
                session.token(), maxAge, true, secure));
        response.addHeader("Set-Cookie", AuthCookies.setCookie(AuthCookies.CSRF_COOKIE,
                session.csrfToken(), maxAge, false, secure));
    }

    private boolean secureCookies() {
        return properties.auth().cookieSecure() || !"local".equals(properties.env());
    }

    private String loginErrorUrl(String message) {
        return consoleBaseUrl() + "/login?error="
                + URLEncoder.encode(message == null ? "登录失败" : message, StandardCharsets.UTF_8);
    }

    private String consoleBaseUrl() {
        String base = properties.auth().oidc().consoleBaseUrl();
        return base == null || base.isBlank() ? "http://localhost:5173" : base.replaceAll("/+$", "");
    }
}

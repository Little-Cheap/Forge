package com.forge.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.forge.api.member.MemberMapper;
import com.forge.common.auth.SessionPrincipal;
import com.forge.common.auth.SessionTokenService;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.identity.AuthConfigView;
import com.forge.contracts.identity.LocalLoginRequest;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/** 本地登录、OIDC 回调与登出的编排逻辑（不依赖数据库与真实 IdP）。 */
class AuthServiceTest {

    private static final UUID TENANT_ID = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    private static final UUID USER_ID = UUID.fromString("018f0000-0000-7000-8000-000000000103");
    private static final UUID ROLE_ID = UUID.fromString("018f0000-0000-7000-8000-000000000303");
    private static final String PASSWORD = "Forge@12345";
    private static final String PASSWORD_HASH =
            "$2b$10$5Ypeiu1D0NvBVk/FqOHAmOmkYItCB/g62gdL7IFt0QwIWiTQSqHPO";
    private static final String ISSUER = "http://127.0.0.1:%d";
    private static final String AUDIENCE = "forge-console";
    private static final String NONCE = "oidc-nonce-1";
    private static final String OIDC_STATE = TENANT_ID + ".state-abc";

    private static HttpServer idpServer;
    private static RSAKey rsaKey;
    private static String issuer;

    private TenantDirectory tenantDirectory;
    private AuthUserMapper userMapper;
    private MemberMapper memberMapper;
    private AuthSessionRepository sessionRepository;
    private AuthAuditService auditService;
    private OidcProviderClient oidcClient;
    private SessionTokenService tokenService;
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @BeforeAll
    static void startMockJwksServer() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        rsaKey = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate())
                .keyID("oidc-test-kid")
                .build();
        idpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] jwks = new JWKSet(rsaKey.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        idpServer.createContext("/jwks", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, jwks.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(jwks);
            }
        });
        idpServer.start();
        issuer = ISSUER.formatted(idpServer.getAddress().getPort());
    }

    @AfterAll
    static void stopMockJwksServer() {
        if (idpServer != null) {
            idpServer.stop(0);
        }
    }

    @BeforeEach
    void setUp() {
        tenantDirectory = mock(TenantDirectory.class);
        userMapper = mock(AuthUserMapper.class);
        memberMapper = mock(MemberMapper.class);
        sessionRepository = mock(AuthSessionRepository.class);
        auditService = mock(AuthAuditService.class);
        oidcClient = mock(OidcProviderClient.class);
        tokenService = new SessionTokenService("auth-service-test-key", "forge", "forge-platform", 60);
    }

    @AfterEach
    void clearContext() {
        TenantContextHolder.clear();
    }

    @Test
    void configHidesLocalLoginOutsideLocalEnv() {
        AuthService prod = newService(props("prod", ForgeProperties.Auth.Mode.oidc, true, false));
        AuthService local = newService(props("local", ForgeProperties.Auth.Mode.local, true, false));

        AuthConfigView prodConfig = prod.config();
        AuthConfigView localConfig = local.config();

        assertThat(prodConfig.localLoginEnabled()).isFalse();
        assertThat(prodConfig.env()).isEqualTo("prod");
        assertThat(localConfig.localLoginEnabled()).isTrue();
    }

    @Test
    void productionConfigurationRejectsEnabledLocalLoginAtStartupCheck() {
        ForgeProperties prodEnabled = props("prod", ForgeProperties.Auth.Mode.oidc, true, false);
        ForgeProperties prodDisabled = props("prod", ForgeProperties.Auth.Mode.oidc, false, false);
        ForgeProperties localEnabled = props("local", ForgeProperties.Auth.Mode.local, true, false);
        ForgeProperties oidcReady = props("prod", ForgeProperties.Auth.Mode.oidc, false, true, false);

        assertThat(prodEnabled.isLocalLoginAllowed()).isFalse();
        assertThat(prodDisabled.isLocalLoginAllowed()).isTrue();
        assertThat(localEnabled.isLocalLoginAllowed()).isTrue();
        assertThat(oidcReady.isOidcConfigured()).isTrue();
    }

    @Test
    void localLoginIsDisabledInProductionAndWhenSwitchOff() {
        stubTenant();
        ForgeException prodError = catchForge(() -> newService(
                props("prod", ForgeProperties.Auth.Mode.oidc, false, false))
                .loginLocal(new LocalLoginRequest("demo", "employee@demo.local", PASSWORD),
                        new MockHttpServletRequest()));
        assertThat(prodError.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);

        ForgeException switchedOff = catchForge(() -> newService(
                props("local", ForgeProperties.Auth.Mode.local, false, false))
                .loginLocal(new LocalLoginRequest("demo", "employee@demo.local", PASSWORD),
                        new MockHttpServletRequest()));
        assertThat(switchedOff.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verifyNoInteractions(userMapper, sessionRepository);
    }

    @Test
    void localLoginSucceedsIssuesSessionAndAudits() {
        ForgeProperties properties = props("local", ForgeProperties.Auth.Mode.local, true, false);
        AuthService service = newService(properties);
        stubTenant();
        AuthUserRow user = new AuthUserRow(USER_ID, "demo-employee", "employee@demo.local", "演示员工",
                PASSWORD_HASH, "active");
        when(userMapper.findByEmail(TENANT_ID, "employee@demo.local")).thenReturn(user);
        when(memberMapper.listRoleKeys(TENANT_ID, USER_ID.toString())).thenReturn(List.of("member"));

        AuthService.IssuedSession session = service.loginLocal(
                new LocalLoginRequest("demo", "employee@demo.local", PASSWORD),
                new MockHttpServletRequest());

        assertThat(session.token()).isNotBlank();
        assertThat(session.csrfToken()).isNotBlank();
        SessionPrincipal principal = tokenService.verify(session.token());
        assertThat(principal.tenantId()).isEqualTo(TENANT_ID);
        assertThat(principal.userId()).isEqualTo(USER_ID);
        assertThat(principal.roles()).containsExactly("member");
        assertThat(principal.authMethod()).isEqualTo("local");
        verify(sessionRepository).createSession(eq(TENANT_ID), eq(USER_ID), any(UUID.class), eq("local"),
                eq(session.csrfToken()), any(), any(), any(OffsetDateTime.class));
        verify(userMapper).touchLastLogin(TENANT_ID, USER_ID);
        verify(auditService).loginSucceeded(any(TenantContext.class), eq("local"));
        assertThat(TenantContextHolder.current()).isNull();
    }

    @Test
    void localLoginRejectsWrongPasswordWithoutCreatingSession() {
        AuthService service = newService(props("local", ForgeProperties.Auth.Mode.local, true, false));
        stubTenant();
        AuthUserRow user = new AuthUserRow(USER_ID, "demo-employee", "employee@demo.local", "演示员工",
                PASSWORD_HASH, "active");
        when(userMapper.findByEmail(TENANT_ID, "employee@demo.local")).thenReturn(user);

        ForgeException error = catchForge(() -> service.loginLocal(
                new LocalLoginRequest("demo", "employee@demo.local", "wrong-password"),
                new MockHttpServletRequest()));

        assertThat(error.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(auditService).loginFailed(any(TenantContext.class), eq("employee@demo.local"),
                eq("INVALID_CREDENTIALS"));
        verify(sessionRepository, never()).createSession(any(), any(), any(), anyString(), anyString(),
                any(), any(), any());
    }

    @Test
    void localLoginRejectsUnknownUserAndDisabledUser() {
        AuthService service = newService(props("local", ForgeProperties.Auth.Mode.local, true, false));
        stubTenant();

        ForgeException unknown = catchForge(() -> service.loginLocal(
                new LocalLoginRequest("demo", "nobody@demo.local", PASSWORD),
                new MockHttpServletRequest()));
        assertThat(unknown.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);

        AuthUserRow disabled = new AuthUserRow(USER_ID, "demo-employee", "employee@demo.local", "演示员工",
                PASSWORD_HASH, "disabled");
        when(userMapper.findByEmail(TENANT_ID, "employee@demo.local")).thenReturn(disabled);
        ForgeException disabledError = catchForge(() -> service.loginLocal(
                new LocalLoginRequest("demo", "employee@demo.local", PASSWORD),
                new MockHttpServletRequest()));
        assertThat(disabledError.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(auditService).loginFailed(any(TenantContext.class), eq("employee@demo.local"),
                eq("USER_DISABLED"));
    }

    @Test
    void localLoginDoesNotResolveUsersAcrossTenants() {
        AuthService service = newService(props("local", ForgeProperties.Auth.Mode.local, true, false));
        stubTenant();
        when(userMapper.findByEmail(TENANT_ID, "admin@other.local")).thenReturn(null);

        ForgeException error = catchForge(() -> service.loginLocal(
                new LocalLoginRequest("demo", "admin@other.local", PASSWORD), new MockHttpServletRequest()));

        assertThat(error.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(userMapper).findByEmail(TENANT_ID, "admin@other.local");
        verify(sessionRepository, never()).createSession(any(), any(), any(), anyString(), anyString(),
                any(), any(), any());
    }

    @Test
    void logoutRevokesSessionAndAudits() {
        AuthService service = newService(props("local", ForgeProperties.Auth.Mode.local, true, false));
        String sessionId = UUID.randomUUID().toString();
        String token = tokenService.issue(TENANT_ID, USER_ID, sessionId, Set.of("member"), Set.of(),
                "演示员工", "employee@demo.local", "local");

        service.logout(token, new MockHttpServletRequest());

        verify(sessionRepository).revokeSession(TENANT_ID, UUID.fromString(sessionId));
        verify(auditService).logout(any(TenantContext.class));
        assertThat(TenantContextHolder.current()).isNull();
    }

    @Test
    void logoutIgnoresInvalidToken() {
        AuthService service = newService(props("local", ForgeProperties.Auth.Mode.local, true, false));

        service.logout("invalid-token", new MockHttpServletRequest());

        verifyNoInteractions(sessionRepository, auditService);
    }

    @Test
    void oidcCallbackRejectsUnknownOrExpiredState() {
        AuthService service = newService(props("local", ForgeProperties.Auth.Mode.local, true, true, false));
        stubTenant();
        when(tenantDirectory.requireActiveById(TENANT_ID))
                .thenReturn(new TenantDirectory.TenantRef(TENANT_ID, "demo", "active", null, null));
        when(sessionRepository.findLoginState(TENANT_ID, OIDC_STATE)).thenReturn(null);

        ForgeException error = catchForge(() -> service.handleOidcCallback("code-1", OIDC_STATE));

        assertThat(error.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(sessionRepository).consumeLoginState(TENANT_ID, OIDC_STATE);
        verify(auditService).loginFailed(any(TenantContext.class), isNull(), eq("OIDC_STATE_INVALID"));
    }

    @Test
    void oidcCallbackValidatesIdTokenAndCreatesSession() throws Exception {
        AuthService service = newService(props("local", ForgeProperties.Auth.Mode.local, true, true, false));
        stubTenant();
        when(tenantDirectory.requireActiveById(TENANT_ID))
                .thenReturn(new TenantDirectory.TenantRef(TENANT_ID, "demo", "active", issuer, AUDIENCE));
        when(sessionRepository.findLoginState(TENANT_ID, OIDC_STATE)).thenReturn(new AuthSessionRepository.LoginState(
                OIDC_STATE, NONCE, "pkce-verifier", "http://localhost:8081/api/v1/auth/oidc/callback",
                "/runs", OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5)));
        when(oidcClient.metadata(issuer)).thenReturn(new OidcProviderClient.ProviderMetadata(
                issuer + "/authorize", issuer + "/token", issuer + "/jwks"));
        String idToken = signIdToken(issuer, AUDIENCE, Instant.now().plusSeconds(300), NONCE);
        when(oidcClient.exchangeCode(issuer, "code-1", "pkce-verifier")).thenReturn(idToken);
        AuthUserRow user = new AuthUserRow(USER_ID, "idp-user-1", "employee@demo.local", "演示员工",
                null, "active");
        when(userMapper.findByIdpSubject(TENANT_ID, "idp-user-1")).thenReturn(user);
        when(memberMapper.listRoleKeys(TENANT_ID, USER_ID.toString())).thenReturn(List.of("member"));

        AuthService.OidcCallbackResult result = service.handleOidcCallback("code-1", OIDC_STATE);

        assertThat(result.returnTo()).isEqualTo("/runs");
        SessionPrincipal principal = tokenService.verify(result.session().token());
        assertThat(principal.authMethod()).isEqualTo("oidc");
        assertThat(principal.roles()).containsExactly("member");
        verify(auditService).loginSucceeded(any(TenantContext.class), eq("oidc"));
    }

    @Test
    void oidcCallbackAuditsInvalidIdTokenWithoutCreatingSession() throws Exception {
        AuthService service = newService(props("local", ForgeProperties.Auth.Mode.local, true, true, false));
        stubTenant();
        when(tenantDirectory.requireActiveById(TENANT_ID))
                .thenReturn(new TenantDirectory.TenantRef(TENANT_ID, "demo", "active", issuer, AUDIENCE));
        when(sessionRepository.findLoginState(TENANT_ID, OIDC_STATE)).thenReturn(new AuthSessionRepository.LoginState(
                OIDC_STATE, NONCE, "pkce-verifier", "http://localhost:8081/api/v1/auth/oidc/callback",
                null, OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5)));
        when(oidcClient.metadata(issuer)).thenReturn(new OidcProviderClient.ProviderMetadata(
                issuer + "/authorize", issuer + "/token", issuer + "/jwks"));
        // issuer 与配置不一致的 ID Token 必须被拒绝
        when(oidcClient.exchangeCode(issuer, "code-1", "pkce-verifier")).thenReturn(
                signIdToken("https://evil.example.com", AUDIENCE, Instant.now().plusSeconds(300), NONCE));

        ForgeException error = catchForge(() -> service.handleOidcCallback("code-1", OIDC_STATE));

        assertThat(error.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(auditService).loginFailed(any(TenantContext.class), isNull(), anyString());
        verify(sessionRepository, never()).createSession(any(), any(), any(), anyString(), anyString(),
                any(), any(), any());
    }

    @Test
    void oidcCallbackRejectsUnprovisionedUserAndAllowsJitWithMemberRole() throws Exception {
        AuthService noJit = newService(props("local", ForgeProperties.Auth.Mode.local, true, true, false));
        stubTenant();
        when(tenantDirectory.requireActiveById(TENANT_ID))
                .thenReturn(new TenantDirectory.TenantRef(TENANT_ID, "demo", "active", issuer, AUDIENCE));
        when(sessionRepository.findLoginState(TENANT_ID, OIDC_STATE)).thenReturn(new AuthSessionRepository.LoginState(
                OIDC_STATE, NONCE, "pkce-verifier", "http://localhost:8081/api/v1/auth/oidc/callback",
                null, OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5)));
        when(oidcClient.metadata(issuer)).thenReturn(new OidcProviderClient.ProviderMetadata(
                issuer + "/authorize", issuer + "/token", issuer + "/jwks"));
        String idToken = signIdToken(issuer, AUDIENCE, Instant.now().plusSeconds(300), NONCE);
        when(oidcClient.exchangeCode(issuer, "code-1", "pkce-verifier")).thenReturn(idToken);

        ForgeException error = catchForge(() -> noJit.handleOidcCallback("code-1", OIDC_STATE));
        assertThat(error.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(auditService).loginFailed(any(TenantContext.class), eq("zhangsan@example.com"),
                eq("OIDC_USER_NOT_PROVISIONED"));

        AuthService jit = newService(props("local", ForgeProperties.Auth.Mode.local, true, true, true));
        stubTenant();
        when(tenantDirectory.requireActiveById(TENANT_ID))
                .thenReturn(new TenantDirectory.TenantRef(TENANT_ID, "demo", "active", issuer, AUDIENCE));
        when(sessionRepository.findLoginState(TENANT_ID, OIDC_STATE)).thenReturn(new AuthSessionRepository.LoginState(
                OIDC_STATE, NONCE, "pkce-verifier", "http://localhost:8081/api/v1/auth/oidc/callback",
                null, OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5)));
        when(oidcClient.metadata(issuer)).thenReturn(new OidcProviderClient.ProviderMetadata(
                issuer + "/authorize", issuer + "/token", issuer + "/jwks"));
        when(oidcClient.exchangeCode(issuer, "code-1", "pkce-verifier")).thenReturn(idToken);
        when(userMapper.findRoleId(TENANT_ID, "member")).thenReturn(ROLE_ID);
        AuthUserRow provisioned = new AuthUserRow(USER_ID, "idp-user-1", "zhangsan@example.com", "张三",
                null, "active");
        when(userMapper.findById(eq(TENANT_ID), any(UUID.class))).thenReturn(provisioned);
        when(memberMapper.listRoleKeys(TENANT_ID, USER_ID.toString())).thenReturn(List.of("member"));

        AuthService.OidcCallbackResult result = jit.handleOidcCallback("code-1", OIDC_STATE);

        assertThat(result.session().principal().roles()).containsExactly("member");
        verify(userMapper).insertUser(any(UUID.class), eq(TENANT_ID), eq("idp-user-1"),
                eq("zhangsan@example.com"), eq("张三"));
        verify(userMapper).bindRole(any(UUID.class), eq(TENANT_ID), anyString(), eq(ROLE_ID));
    }

    private void stubTenant() {
        when(tenantDirectory.requireActive("demo"))
                .thenReturn(new TenantDirectory.TenantRef(TENANT_ID, "demo", "active", null, null));
    }

    private AuthService newService(ForgeProperties properties) {
        return new AuthService(properties, tenantDirectory, userMapper, memberMapper, sessionRepository,
                tokenService, auditService, oidcClient, passwordEncoder);
    }

    private static ForgeProperties props(String env, ForgeProperties.Auth.Mode mode, boolean localLogin,
                                         boolean jitProvision) {
        return props(env, mode, localLogin, false, jitProvision);
    }

    private static ForgeProperties props(String env, ForgeProperties.Auth.Mode mode, boolean localLogin,
                                         boolean oidcEnabled, boolean jitProvision) {
        ForgeProperties.Oidc oidc = new ForgeProperties.Oidc(oidcEnabled, oidcEnabled ? issuer : "",
                AUDIENCE, "client-secret", "http://localhost:8081/api/v1/auth/oidc/callback",
                "openid profile email", jitProvision, "http://localhost:5173");
        ForgeProperties.Auth auth = new ForgeProperties.Auth(mode, localLogin, "forge", "forge-platform",
                "auth-service-test-key", 480, false, oidc);
        return new ForgeProperties(env, "forge-api", auth,
                new ForgeProperties.Tenancy(TENANT_ID, USER_ID, "demo", List.of("member")),
                new ForgeProperties.Internal("internal-test-token"),
                new ForgeProperties.Audit(true, 200),
                new ForgeProperties.Gateway("http://localhost:8083", 3000),
                new ForgeProperties.Mcp("", 5, 30, 60, true));
    }

    private static String signIdToken(String tokenIssuer, String audience, Instant expiresAt, String nonce)
            throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(tokenIssuer)
                .audience(audience)
                .subject("idp-user-1")
                .issueTime(new Date())
                .expirationTime(Date.from(expiresAt))
                .claim("nonce", nonce)
                .claim("email", "zhangsan@example.com")
                .claim("name", "张三")
                .claim("preferred_username", "zhangsan")
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("oidc-test-kid").build(), claims);
        jwt.sign(new RSASSASigner(rsaKey));
        return jwt.serialize();
    }

    private static ForgeException catchForge(ThrowingCallable callable) {
        try {
            callable.call();
        } catch (ForgeException ex) {
            return ex;
        } catch (Exception ex) {
            throw new AssertionError("期望抛出 ForgeException，实际为 " + ex, ex);
        }
        throw new AssertionError("期望抛出 ForgeException，但调用成功");
    }

    @FunctionalInterface
    private interface ThrowingCallable {
        void call() throws Exception;
    }
}

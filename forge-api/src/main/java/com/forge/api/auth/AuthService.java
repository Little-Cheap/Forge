package com.forge.api.auth;

import com.forge.api.member.MemberMapper;
import com.forge.common.auth.OidcTokenValidator;
import com.forge.common.auth.SessionPrincipal;
import com.forge.common.auth.SessionTokenService;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.web.RequestContextHolder;
import com.forge.contracts.identity.AuthConfigView;
import com.forge.contracts.identity.LocalLoginRequest;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 登录编排：本地账号密码（仅 local）与 OIDC 授权码 + PKCE。
 *
 * <p>所有用户查询都在目标租户上下文内执行，跨租户不可见由 RLS 兜底；
 * 登录成功后统一签发平台会话令牌，后续请求不再信任任何身份请求头。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    /** 用户不存在时也执行一次 BCrypt，降低通过响应时间枚举账号的风险。 */
    private static final String DUMMY_HASH =
            "$2b$10$5Ypeiu1D0NvBVk/FqOHAmOmkYItCB/g62gdL7IFt0QwIWiTQSqHPO";

    private final ForgeProperties properties;
    private final TenantDirectory tenantDirectory;
    private final AuthUserMapper userMapper;
    private final MemberMapper memberMapper;
    private final AuthSessionRepository sessionRepository;
    private final SessionTokenService tokenService;
    private final AuthAuditService auditService;
    private final OidcProviderClient oidcClient;
    private final PasswordEncoder passwordEncoder;
    private final Map<String, OidcTokenValidator> validators = new ConcurrentHashMap<>();

    public AuthService(ForgeProperties properties, TenantDirectory tenantDirectory, AuthUserMapper userMapper,
                       MemberMapper memberMapper, AuthSessionRepository sessionRepository,
                       SessionTokenService tokenService, AuthAuditService auditService,
                       OidcProviderClient oidcClient, PasswordEncoder passwordEncoder) {
        this.properties = properties;
        this.tenantDirectory = tenantDirectory;
        this.userMapper = userMapper;
        this.memberMapper = memberMapper;
        this.sessionRepository = sessionRepository;
        this.tokenService = tokenService;
        this.auditService = auditService;
        this.oidcClient = oidcClient;
        this.passwordEncoder = passwordEncoder;
    }

    public AuthConfigView config() {
        ForgeProperties.Oidc oidc = properties.auth().oidc();
        boolean localLoginEnabled = properties.auth().localLoginEnabled() && "local".equals(properties.env());
        return new AuthConfigView(
                properties.env(),
                properties.auth().mode().name(),
                localLoginEnabled,
                oidc.enabled(),
                displayNameOf(oidc.issuer()),
                properties.tenancy().defaultTenantCode());
    }

    @Transactional
    public IssuedSession loginLocal(LocalLoginRequest request, HttpServletRequest httpRequest) {
        if (!properties.auth().localLoginEnabled() || !"local".equals(properties.env())) {
            throw ForgeException.forbidden("本地账号密码登录已禁用，请使用企业 SSO");
        }
        TenantDirectory.TenantRef tenant = tenantDirectory.requireActive(request.tenantCode());
        TenantContext base = anonymousContext(tenant.id());
        TenantContextHolder.set(base);
        try {
            AuthUserRow user = userMapper.findByEmail(tenant.id(), request.email());
            boolean matched = passwordEncoder.matches(request.password(),
                    user == null || user.passwordHash() == null ? DUMMY_HASH : user.passwordHash());
            if (user == null || user.passwordHash() == null || !matched) {
                auditService.loginFailed(base, request.email(), "INVALID_CREDENTIALS");
                throw ForgeException.unauthorized("账号或密码错误");
            }
            if (!"active".equals(user.status())) {
                auditService.loginFailed(base, request.email(), "USER_DISABLED");
                throw ForgeException.unauthorized("账号已停用，请联系管理员");
            }
            Set<String> roles = rolesOf(tenant.id(), user.id());
            IssuedSession session = createSession(tenant.id(), user, roles, "local", httpRequest);
            auditService.loginSucceeded(session.principal().toTenantContext(RequestContextHolder.traceId()),
                    "local");
            return session;
        } finally {
            TenantContextHolder.clear();
        }
    }

    @Transactional
    public OidcStartResult beginOidc(String tenantCode, String returnTo) {
        ForgeProperties.Oidc oidc = properties.auth().oidc();
        if (!oidc.enabled()) {
            throw ForgeException.forbidden("OIDC 登录未启用");
        }
        TenantDirectory.TenantRef tenant = tenantDirectory.requireActive(tenantCode);
        TenantContext base = anonymousContext(tenant.id());
        TenantContextHolder.set(base);
        try {
            String state = tenant.id() + "." + randomToken(24);
            String nonce = randomToken(24);
            String verifier = randomToken(32);
            String challenge = pkceChallenge(verifier);
            sessionRepository.createLoginState(tenant.id(), state, nonce, verifier, oidc.redirectUri(),
                    sanitizeReturnTo(returnTo), OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(10));
            String issuer = issuerOf(tenant);
            return new OidcStartResult(oidcClient.authorizationUrl(issuer, state, nonce, challenge), state);
        } finally {
            TenantContextHolder.clear();
        }
    }

    @Transactional
    public OidcCallbackResult handleOidcCallback(String code, String state) {
        if (!properties.auth().oidc().enabled()) {
            throw ForgeException.forbidden("OIDC 登录未启用");
        }
        UUID tenantId = tenantIdFromState(state);
        TenantDirectory.TenantRef tenant = tenantDirectory.requireActiveById(tenantId);
        TenantContext base = anonymousContext(tenant.id());
        TenantContextHolder.set(base);
        try {
            AuthSessionRepository.LoginState loginState = sessionRepository.findLoginState(tenant.id(), state);
            if (loginState == null
                    || loginState.expiresAt().isBefore(OffsetDateTime.now(ZoneOffset.UTC))) {
                sessionRepository.consumeLoginState(tenant.id(), state);
                auditService.loginFailed(base, null, "OIDC_STATE_INVALID");
                throw ForgeException.unauthorized("登录状态已过期，请重新登录");
            }
            sessionRepository.consumeLoginState(tenant.id(), state);

            String issuer = issuerOf(tenant);
            OidcTokenValidator.OidcIdentity identity;
            try {
                String idToken = oidcClient.exchangeCode(issuer, code, loginState.codeVerifier());
                OidcTokenValidator validator = validators.computeIfAbsent(issuer,
                        key -> OidcTokenValidator.remote(key, properties.auth().oidc().clientId(),
                                oidcClient.metadata(key).jwksUri()));
                identity = validator.validate(idToken, loginState.nonce());
            } catch (ForgeException ex) {
                // 授权码兑换或令牌校验失败同样属于登录失败，需要落审计。
                auditService.loginFailed(base, null, ex.getCode());
                throw ex;
            }

            AuthUserRow user = userMapper.findByIdpSubject(tenant.id(), identity.subject());
            if (user == null && identity.email() != null && !identity.email().isBlank()) {
                user = userMapper.findByEmail(tenant.id(), identity.email());
            }
            if (user == null && properties.auth().oidc().jitProvision()) {
                user = provisionUser(tenant.id(), identity);
            }
            if (user == null) {
                auditService.loginFailed(base, identity.email(), "OIDC_USER_NOT_PROVISIONED");
                throw ForgeException.forbidden("当前账号尚未开通平台访问权限，请联系管理员");
            }
            if (!"active".equals(user.status())) {
                auditService.loginFailed(base, identity.email(), "USER_DISABLED");
                throw ForgeException.unauthorized("账号已停用，请联系管理员");
            }
            Set<String> roles = rolesOf(tenant.id(), user.id());
            IssuedSession session = createSession(tenant.id(), user, roles, "oidc", null);
            auditService.loginSucceeded(session.principal().toTenantContext(RequestContextHolder.traceId()),
                    "oidc");
            return new OidcCallbackResult(session, loginState.returnTo());
        } finally {
            TenantContextHolder.clear();
        }
    }

    @Transactional
    public void logout(String sessionToken, HttpServletRequest request) {
        if (sessionToken == null || sessionToken.isBlank()) {
            return;
        }
        SessionPrincipal principal;
        try {
            principal = tokenService.verify(sessionToken);
        } catch (ForgeException ex) {
            return;
        }
        TenantContext context = principal.toTenantContext(RequestContextHolder.traceId());
        TenantContextHolder.set(context);
        try {
            if (principal.sessionId() != null) {
                sessionRepository.revokeSession(principal.tenantId(), UUID.fromString(principal.sessionId()));
            }
            auditService.logout(context);
        } finally {
            TenantContextHolder.clear();
        }
    }

    private AuthUserRow provisionUser(UUID tenantId, OidcTokenValidator.OidcIdentity identity) {
        String email = identity.email() == null || identity.email().isBlank()
                ? identity.subject() + "@idp.local" : identity.email();
        String displayName = identity.name() == null || identity.name().isBlank()
                ? identity.preferredUsername() == null || identity.preferredUsername().isBlank()
                        ? email : identity.preferredUsername()
                : identity.name();
        UUID userId = com.forge.common.id.Uuid7.generate();
        userMapper.insertUser(userId, tenantId, identity.subject(), email, displayName);
        UUID memberRole = userMapper.findRoleId(tenantId, "member");
        if (memberRole != null) {
            userMapper.bindRole(com.forge.common.id.Uuid7.generate(), tenantId, userId.toString(), memberRole);
        }
        return userMapper.findById(tenantId, userId);
    }

    private IssuedSession createSession(UUID tenantId, AuthUserRow user, Set<String> roles,
                                        String authMethod, HttpServletRequest request) {
        UUID sessionId = AuthSessionRepository.newSessionId();
        String csrfToken = randomToken(32);
        OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC)
                .plusSeconds(tokenService.ttlSeconds());
        sessionRepository.createSession(tenantId, user.id(), sessionId, authMethod, csrfToken,
                request == null ? null : clientIp(request),
                request == null ? null : request.getHeader("User-Agent"),
                expiresAt);
        userMapper.touchLastLogin(tenantId, user.id());
        String token = tokenService.issue(tenantId, user.id(), sessionId.toString(), roles, Set.of(),
                user.displayName(), user.email(), authMethod);
        SessionPrincipal principal = new SessionPrincipal(tenantId, user.id(), sessionId.toString(), roles,
                Set.of(), user.displayName(), user.email(), authMethod, expiresAt.toInstant());
        return new IssuedSession(principal, token, csrfToken);
    }

    private Set<String> rolesOf(UUID tenantId, UUID userId) {
        List<String> roles = memberMapper.listRoleKeys(tenantId, userId.toString());
        return roles == null ? Set.of() : new LinkedHashSet<>(roles);
    }

    private TenantContext anonymousContext(UUID tenantId) {
        return new TenantContext(tenantId, null, null, Set.of(), Set.of(), IsolationLevel.L0,
                RequestContextHolder.traceId());
    }

    private String issuerOf(TenantDirectory.TenantRef tenant) {
        if (tenant.idpIssuer() != null && !tenant.idpIssuer().isBlank()) {
            return tenant.idpIssuer();
        }
        return properties.auth().oidc().issuer();
    }

    private static UUID tenantIdFromState(String state) {
        if (state == null) {
            throw ForgeException.unauthorized("OIDC state 缺失");
        }
        int separator = state.indexOf('.');
        if (separator <= 0) {
            throw ForgeException.unauthorized("OIDC state 不合法");
        }
        try {
            return UUID.fromString(state.substring(0, separator));
        } catch (IllegalArgumentException ex) {
            throw ForgeException.unauthorized("OIDC state 不合法");
        }
    }

    private static String sanitizeReturnTo(String returnTo) {
        if (returnTo == null || returnTo.isBlank() || !returnTo.startsWith("/") || returnTo.startsWith("//")) {
            return "/ask";
        }
        return returnTo;
    }

    private static String displayNameOf(String issuer) {
        try {
            String host = URI.create(issuer).getHost();
            return host == null || host.isBlank() ? "企业 SSO" : "企业 SSO · " + host;
        } catch (RuntimeException ex) {
            return "企业 SSO";
        }
    }

    private static String pkceChallenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw ForgeException.internal("PKCE_UNAVAILABLE", "无法生成 PKCE 校验值", ex);
        }
    }

    private static String randomToken(int bytes) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    public record IssuedSession(SessionPrincipal principal, String token, String csrfToken) {
    }

    public record OidcStartResult(String authorizationUrl, String state) {
    }

    public record OidcCallbackResult(IssuedSession session, String returnTo) {
    }
}

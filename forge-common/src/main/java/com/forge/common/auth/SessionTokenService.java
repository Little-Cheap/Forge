package com.forge.common.auth;

import com.forge.common.error.ForgeException;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 平台会话令牌：HttpOnly Cookie 中承载的 HS256 JWT。
 *
 * <p>各服务用同一签名密钥本地校验 issuer/audience/签名/过期，不信任任何 X-Forge 身份头。
 * 令牌只携带租户、用户、会话与角色，细粒度权限仍由业务侧实时判断。
 */
public final class SessionTokenService {

    private static final String LOCAL_DEFAULT_KEY = "forge-local-dev-session-signing-key-change-me";

    private final MACSigner signer;
    private final MACVerifier verifier;
    private final String issuer;
    private final String audience;
    private final int ttlSeconds;

    public SessionTokenService(String signingKey, String issuer, String audience, int ttlMinutes) {
        String secret = signingKey == null || signingKey.isBlank() ? LOCAL_DEFAULT_KEY : signingKey;
        this.issuer = issuer;
        this.audience = audience;
        this.ttlSeconds = Math.max(60, ttlMinutes * 60);
        try {
            byte[] key = MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8));
            this.signer = new MACSigner(key);
            this.verifier = new MACVerifier(key);
        } catch (NoSuchAlgorithmException | JOSEException ex) {
            throw new IllegalStateException("初始化会话签名密钥失败", ex);
        }
    }

    public int ttlSeconds() {
        return ttlSeconds;
    }

    public String issue(UUID tenantId, UUID userId, String sessionId, Set<String> roles, Set<String> scopes,
                        String displayName, String email, String authMethod) {
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(ttlSeconds);
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(audience)
                .subject(userId.toString())
                .claim("tid", tenantId.toString())
                .claim("sid", sessionId)
                .claim("roles", List.copyOf(roles == null ? Set.of() : roles))
                .claim("scope", String.join(" ", scopes == null ? Set.of() : scopes))
                .claim("amr", List.of(authMethod == null ? "local" : authMethod))
                .issueTime(Date.from(now))
                .expirationTime(Date.from(expiresAt));
        if (displayName != null) {
            claims.claim("name", displayName);
        }
        if (email != null) {
            claims.claim("email", email);
        }
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
            jwt.sign(signer);
            return jwt.serialize();
        } catch (JOSEException ex) {
            throw ForgeException.internal("SESSION_SIGN_FAILED", "会话令牌签发失败", ex);
        }
    }

    /** 校验失败统一抛 401，不区分签名错误、过期或声明不匹配，避免给攻击者反馈。 */
    public SessionPrincipal verify(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())) {
                throw invalid();
            }
            if (!jwt.verify(verifier)) {
                throw invalid();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            if (!issuer.equals(claims.getIssuer())) {
                throw invalid();
            }
            if (claims.getAudience() == null || !claims.getAudience().contains(audience)) {
                throw invalid();
            }
            Date expiration = claims.getExpirationTime();
            if (expiration == null || !expiration.toInstant().isAfter(Instant.now())) {
                throw invalid();
            }
            UUID tenantId = UUID.fromString(claims.getStringClaim("tid"));
            UUID userId = UUID.fromString(claims.getSubject());
            String sessionId = claims.getStringClaim("sid");
            List<String> roleList = claims.getStringListClaim("roles");
            Set<String> roles = roleList == null ? Set.of() : new LinkedHashSet<>(roleList);
            String scopeValue = claims.getStringClaim("scope");
            Set<String> scopes = scopeValue == null || scopeValue.isBlank()
                    ? Set.of() : new LinkedHashSet<>(List.of(scopeValue.split("\\s+")));
            List<String> amr = claims.getStringListClaim("amr");
            return new SessionPrincipal(tenantId, userId, sessionId, roles, scopes,
                    claims.getStringClaim("name"), claims.getStringClaim("email"),
                    amr == null || amr.isEmpty() ? "local" : amr.get(0),
                    expiration.toInstant());
        } catch (ForgeException ex) {
            throw ex;
        } catch (RuntimeException | JOSEException ex) {
            throw invalid();
        } catch (java.text.ParseException ex) {
            throw invalid();
        }
    }

    public static ForgeException invalid() {
        return ForgeException.unauthorized("登录会话无效或已过期，请重新登录");
    }
}

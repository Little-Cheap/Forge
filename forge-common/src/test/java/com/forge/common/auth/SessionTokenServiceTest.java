package com.forge.common.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.forge.common.error.ForgeException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 平台会话 JWT 的签发、校验与失败关闭（签名/issuer/audience/过期/篡改）。 */
class SessionTokenServiceTest {

    private static final String KEY = "unit-test-signing-key";
    private static final String ISSUER = "forge-unit";
    private static final String AUDIENCE = "forge-platform-unit";

    private final SessionTokenService service = new SessionTokenService(KEY, ISSUER, AUDIENCE, 30);

    @Test
    void issuedTokenContainsSessionClaimsAndVerifies() {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        String sessionId = UUID.randomUUID().toString();

        String token = service.issue(tenantId, userId, sessionId, Set.of("tenant_admin", "member"),
                Set.of("agent:read"), "测试用户", "user@demo.local", "local");
        SessionPrincipal principal = service.verify(token);

        assertThat(principal.tenantId()).isEqualTo(tenantId);
        assertThat(principal.userId()).isEqualTo(userId);
        assertThat(principal.sessionId()).isEqualTo(sessionId);
        assertThat(principal.roles()).containsExactlyInAnyOrder("tenant_admin", "member");
        assertThat(principal.scopes()).containsExactly("agent:read");
        assertThat(principal.displayName()).isEqualTo("测试用户");
        assertThat(principal.email()).isEqualTo("user@demo.local");
        assertThat(principal.authMethod()).isEqualTo("local");
        assertThat(principal.expiresAt()).isAfter(Instant.now());
    }

    @Test
    void rejectsTokenSignedWithAnotherKey() {
        String token = service.issue(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID().toString(),
                Set.of("member"), Set.of(), "u", "u@demo.local", "local");
        SessionTokenService other = new SessionTokenService("another-key", ISSUER, AUDIENCE, 30);

        assertThatThrownBy(() -> other.verify(token))
                .isInstanceOf(ForgeException.class)
                .satisfies(ex -> assertThat(((ForgeException) ex).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    @Test
    void rejectsTamperedPayload() {
        String token = service.issue(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID().toString(),
                Set.of("member"), Set.of(), "u", "u@demo.local", "local");
        String[] parts = token.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "x." + parts[2];

        assertThatThrownBy(() -> service.verify(tampered)).isInstanceOf(ForgeException.class);
    }

    @Test
    void rejectsWrongIssuerAndAudience() {
        String token = service.issue(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID().toString(),
                Set.of("member"), Set.of(), "u", "u@demo.local", "local");
        SessionTokenService wrongIssuer = new SessionTokenService(KEY, "other-issuer", AUDIENCE, 30);
        SessionTokenService wrongAudience = new SessionTokenService(KEY, ISSUER, "other-audience", 30);

        assertThatThrownBy(() -> wrongIssuer.verify(token)).isInstanceOf(ForgeException.class);
        assertThatThrownBy(() -> wrongAudience.verify(token)).isInstanceOf(ForgeException.class);
    }

    @Test
    void rejectsExpiredToken() throws Exception {
        byte[] key = MessageDigest.getInstance("SHA-256").digest(KEY.getBytes(StandardCharsets.UTF_8));
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .subject(UUID.randomUUID().toString())
                .claim("tid", UUID.randomUUID().toString())
                .claim("sid", UUID.randomUUID().toString())
                .claim("roles", List.of("member"))
                .expirationTime(Date.from(Instant.now().minusSeconds(300)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(key));

        assertThatThrownBy(() -> service.verify(jwt.serialize()))
                .isInstanceOf(ForgeException.class)
                .satisfies(ex -> assertThat(((ForgeException) ex).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    @Test
    void rejectsGarbageToken() {
        assertThatThrownBy(() -> service.verify("not-a-jwt")).isInstanceOf(ForgeException.class);
    }
}

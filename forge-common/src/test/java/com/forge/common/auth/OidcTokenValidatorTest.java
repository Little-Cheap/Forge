package com.forge.common.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.forge.common.error.ForgeException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** OIDC ID Token 校验：合法签名通过，issuer/audience/过期/nonce/签名/算法不符均拒绝。 */
class OidcTokenValidatorTest {

    private static final String ISSUER = "https://idp.example.com/realms/forge";
    private static final String AUDIENCE = "forge-console";
    private static final String NONCE = "nonce-123";

    private static RSAKey signingKey;
    private static OidcTokenValidator validator;

    @BeforeAll
    static void setUp() throws Exception {
        signingKey = rsaKey("test-kid");
        JWKSet publicJwks = new JWKSet(signingKey.toPublicJWK());
        validator = new OidcTokenValidator(ISSUER, AUDIENCE,
                new ImmutableJWKSet<SecurityContext>(publicJwks));
    }

    @Test
    void acceptsValidIdToken() throws Exception {
        String token = sign(ISSUER, AUDIENCE, Instant.now().plusSeconds(300), NONCE, signingKey, "test-kid");

        OidcTokenValidator.OidcIdentity identity = validator.validate(token, NONCE);

        assertThat(identity.subject()).isEqualTo("idp-user-1");
        assertThat(identity.email()).isEqualTo("zhang@example.com");
        assertThat(identity.name()).isEqualTo("张三");
        assertThat(identity.preferredUsername()).isEqualTo("zhangsan");
    }

    @Test
    void rejectsWrongIssuer() throws Exception {
        String token = sign("https://evil-idp.example.com", AUDIENCE, Instant.now().plusSeconds(300),
                NONCE, signingKey, "test-kid");
        assertUnauthorized(token, NONCE);
    }

    @Test
    void rejectsWrongAudience() throws Exception {
        String token = sign(ISSUER, "another-client", Instant.now().plusSeconds(300),
                NONCE, signingKey, "test-kid");
        assertUnauthorized(token, NONCE);
    }

    @Test
    void rejectsExpiredToken() throws Exception {
        String token = sign(ISSUER, AUDIENCE, Instant.now().minusSeconds(300),
                NONCE, signingKey, "test-kid");
        assertUnauthorized(token, NONCE);
    }

    @Test
    void rejectsWrongOrMissingNonce() throws Exception {
        String wrongNonce = sign(ISSUER, AUDIENCE, Instant.now().plusSeconds(300), "other-nonce",
                signingKey, "test-kid");
        String missingNonce = sign(ISSUER, AUDIENCE, Instant.now().plusSeconds(300), null,
                signingKey, "test-kid");
        assertUnauthorized(wrongNonce, NONCE);
        assertUnauthorized(missingNonce, NONCE);
    }

    @Test
    void rejectsTokenSignedByUnknownKey() throws Exception {
        RSAKey attacker = rsaKey("test-kid");
        String token = sign(ISSUER, AUDIENCE, Instant.now().plusSeconds(300), NONCE, attacker, "test-kid");
        assertUnauthorized(token, NONCE);
    }

    @Test
    void rejectsSymmetricallySignedToken() throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),
                baseClaims(ISSUER, AUDIENCE, Instant.now().plusSeconds(300), NONCE).build());
        jwt.sign(new MACSigner("0123456789abcdef0123456789abcdef"));
        assertUnauthorized(jwt.serialize(), NONCE);
    }

    private static void assertUnauthorized(String token, String nonce) {
        assertThatThrownBy(() -> validator.validate(token, nonce))
                .isInstanceOf(ForgeException.class)
                .satisfies(ex -> assertThat(((ForgeException) ex).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    private static String sign(String issuer, String audience, Instant expiresAt, String nonce,
                               RSAKey key, String kid) throws Exception {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(kid).build(),
                baseClaims(issuer, audience, expiresAt, nonce).build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private static JWTClaimsSet.Builder baseClaims(String issuer, String audience, Instant expiresAt,
                                                   String nonce) {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(audience)
                .subject("idp-user-1")
                .issueTime(new Date())
                .expirationTime(Date.from(expiresAt))
                .claim("email", "zhang@example.com")
                .claim("name", "张三")
                .claim("preferred_username", "zhangsan");
        if (nonce != null) {
            builder.claim("nonce", nonce);
        }
        return builder;
    }

    private static RSAKey rsaKey(String kid) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate())
                .keyID(kid)
                .build();
    }
}

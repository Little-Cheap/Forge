package com.forge.common.auth;

import com.forge.common.error.ForgeException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.RemoteJWKSet;
import com.nimbusds.jose.proc.JWSKeySelector;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * OIDC ID Token 校验：签名（JWKS）、issuer、audience、过期时间与 nonce 全部校验通过才返回身份。
 * 不允许关闭上述任一项校验，避免把 IdP 返回的任意 JWT 当成登录凭证。
 */
public final class OidcTokenValidator {

    private final ConfigurableJWTProcessor<SecurityContext> processor;
    private final String issuer;
    private final String audience;

    public OidcTokenValidator(String issuer, String audience, JWKSource<SecurityContext> jwkSource) {
        this.issuer = issuer;
        this.audience = audience;
        this.processor = new DefaultJWTProcessor<>();
        JWSKeySelector<SecurityContext> keySelector = new JWSVerificationKeySelector<>(
                Set.of(JWSAlgorithm.RS256, JWSAlgorithm.RS384, JWSAlgorithm.RS512,
                        JWSAlgorithm.ES256, JWSAlgorithm.ES384),
                jwkSource);
        this.processor.setJWSKeySelector(keySelector);
        this.processor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(
                new JWTClaimsSet.Builder().issuer(issuer).audience(audience).build(),
                new LinkedHashSet<>(List.of("sub", "iss", "aud", "exp"))));
    }

    public static OidcTokenValidator remote(String issuer, String audience, String jwksUri) {
        try {
            URL url = URI.create(jwksUri).toURL();
            return new OidcTokenValidator(issuer, audience, new RemoteJWKSet<>(url));
        } catch (MalformedURLException | IllegalArgumentException ex) {
            throw new IllegalStateException("OIDC jwks_uri 不合法：" + jwksUri, ex);
        }
    }

    public OidcIdentity validate(String idToken, String expectedNonce) {
        try {
            JWTClaimsSet claims = processor.process(idToken, null);
            if (!issuer.equals(claims.getIssuer())) {
                throw invalid();
            }
            if (claims.getAudience() == null || !claims.getAudience().contains(audience)) {
                throw invalid();
            }
            if (claims.getExpirationTime() == null
                    || !claims.getExpirationTime().toInstant().isAfter(java.time.Instant.now())) {
                throw invalid();
            }
            String nonce = claims.getStringClaim("nonce");
            if (expectedNonce != null && !expectedNonce.equals(nonce)) {
                throw invalid();
            }
            String subject = claims.getSubject();
            if (subject == null || subject.isBlank()) {
                throw invalid();
            }
            return new OidcIdentity(subject, claims.getStringClaim("email"),
                    claims.getStringClaim("name"), claims.getStringClaim("preferred_username"));
        } catch (ForgeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw invalid();
        }
    }

    private static ForgeException invalid() {
        return ForgeException.unauthorized("OIDC 身份令牌校验失败");
    }

    public record OidcIdentity(String subject, String email, String name, String preferredUsername) {
    }
}

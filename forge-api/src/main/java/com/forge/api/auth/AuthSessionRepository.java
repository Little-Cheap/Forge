package com.forge.api.auth;

import com.forge.common.db.TenantRlsSupport;
import com.forge.common.id.Uuid7;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 服务端会话与 OIDC 登录事务存储；全部在租户 RLS 上下文中读写。 */
@Repository
public class AuthSessionRepository {

    private final JdbcTemplate jdbcTemplate;

    public AuthSessionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void createSession(UUID tenantId, UUID userId, UUID sessionId, String authMethod,
                              String csrfToken, String ip, String userAgent, OffsetDateTime expiresAt) {
        TenantRlsSupport.apply(jdbcTemplate);
        jdbcTemplate.update("""
                INSERT INTO cp.auth_session
                    (id, tenant_id, user_id, auth_method, csrf_token, ip, user_agent, expires_at)
                VALUES (?, ?, ?, ?, ?, CAST(? AS inet), ?, ?)
                """, sessionId, tenantId, userId, authMethod, csrfToken, ip, userAgent, expiresAt);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeSession(UUID tenantId, UUID sessionId) {
        TenantRlsSupport.apply(jdbcTemplate);
        jdbcTemplate.update("""
                UPDATE cp.auth_session SET revoked_at = now()
                 WHERE tenant_id = ? AND id = ? AND revoked_at IS NULL
                """, tenantId, sessionId);
    }

    /** 会话仍有效：存在、属于该用户、未吊销且未过期；登出后立即失效。 */
    @Transactional(readOnly = true)
    public boolean isActive(UUID tenantId, UUID sessionId, UUID userId) {
        TenantRlsSupport.apply(jdbcTemplate);
        List<Boolean> rows = jdbcTemplate.queryForList("""
                SELECT (revoked_at IS NULL AND expires_at > now()) AS active
                  FROM cp.auth_session
                 WHERE tenant_id = ? AND id = ? AND user_id = ?
                """, Boolean.class, tenantId, sessionId, userId);
        return rows.size() == 1 && Boolean.TRUE.equals(rows.get(0));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void createLoginState(UUID tenantId, String state, String nonce, String codeVerifier,
                                 String redirectUri, String returnTo, OffsetDateTime expiresAt) {
        TenantRlsSupport.apply(jdbcTemplate);
        jdbcTemplate.update("""
                INSERT INTO cp.auth_login_state
                    (state, tenant_id, nonce, code_verifier, redirect_uri, return_to, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, state, tenantId, nonce, codeVerifier, redirectUri, returnTo, expiresAt);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void consumeLoginState(UUID tenantId, String state) {
        TenantRlsSupport.apply(jdbcTemplate);
        jdbcTemplate.update("DELETE FROM cp.auth_login_state WHERE tenant_id = ? AND state = ?",
                tenantId, state);
    }

    @Transactional(readOnly = true)
    public LoginState findLoginState(UUID tenantId, String state) {
        TenantRlsSupport.apply(jdbcTemplate);
        return jdbcTemplate.query("""
                        SELECT state, nonce, code_verifier, redirect_uri, return_to, expires_at
                          FROM cp.auth_login_state
                         WHERE tenant_id = ? AND state = ?
                        """,
                (rs, rowNum) -> new LoginState(
                        rs.getString("state"),
                        rs.getString("nonce"),
                        rs.getString("code_verifier"),
                        rs.getString("redirect_uri"),
                        rs.getString("return_to"),
                        rs.getObject("expires_at", OffsetDateTime.class)),
                tenantId, state).stream().findFirst().orElse(null);
    }

    public static UUID newSessionId() {
        return Uuid7.generate();
    }

    public record LoginState(String state, String nonce, String codeVerifier, String redirectUri,
                             String returnTo, OffsetDateTime expiresAt) {
    }
}

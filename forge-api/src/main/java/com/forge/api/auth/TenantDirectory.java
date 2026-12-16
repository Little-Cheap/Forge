package com.forge.api.auth;

import com.forge.common.error.ForgeException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 预认证租户目录：只按租户短码解析租户 ID 与 IdP 路由。
 *
 * <p>这是登录前唯一不依赖租户上下文的查询，表内只含路由元数据，不含业务数据；
 * 拿到租户 ID 后所有业务查询仍在 RLS 上下文中执行。
 */
@Service
public class TenantDirectory {

    private static final long CACHE_TTL_MILLIS = 60_000;

    private final JdbcTemplate jdbcTemplate;
    private final Map<String, CachedTenant> cache = new ConcurrentHashMap<>();

    public TenantDirectory(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public TenantRef requireActive(String code) {
        if (code == null || code.isBlank()) {
            throw ForgeException.badRequest("INVALID_ARGUMENT", "租户短码不能为空");
        }
        TenantRef tenant = find(code.trim().toLowerCase())
                .orElseThrow(() -> ForgeException.unauthorized("租户不存在或已停用"));
        if (!"active".equals(tenant.status())) {
            throw ForgeException.unauthorized("租户已停用，请联系管理员");
        }
        return tenant;
    }

    public Optional<TenantRef> find(String code) {        CachedTenant cached = cache.get(code);
        long now = System.currentTimeMillis();
        if (cached != null && cached.expiresAt() > now) {
            return Optional.of(cached.tenant());
        }
        Optional<TenantRef> tenant = jdbcTemplate.query("""
                        SELECT tenant_id, code, status, idp_issuer, idp_client_id
                          FROM cp.tenant_directory
                         WHERE code = ?
                        """,
                (rs, rowNum) -> new TenantRef(
                        rs.getObject("tenant_id", UUID.class),
                        rs.getString("code"),
                        rs.getString("status"),
                        rs.getString("idp_issuer"),
                        rs.getString("idp_client_id")),
                code).stream().findFirst();
        tenant.ifPresent(value -> cache.put(code, new CachedTenant(value, now + CACHE_TTL_MILLIS)));
        return tenant;
    }

    public void invalidate(String code) {
        if (code != null) {
            cache.remove(code.toLowerCase());
        }
    }

    /** 登录回调已从 state 中拿到租户 ID，这里只校验租户仍为 active。 */
    public TenantRef requireActiveById(UUID tenantId) {
        TenantRef tenant = jdbcTemplate.query("""
                        SELECT tenant_id, code, status, idp_issuer, idp_client_id
                          FROM cp.tenant_directory
                         WHERE tenant_id = ?
                        """,
                (rs, rowNum) -> new TenantRef(
                        rs.getObject("tenant_id", UUID.class),
                        rs.getString("code"),
                        rs.getString("status"),
                        rs.getString("idp_issuer"),
                        rs.getString("idp_client_id")),
                tenantId).stream().findFirst()
                .orElseThrow(() -> ForgeException.unauthorized("租户不存在或已停用"));
        if (!"active".equals(tenant.status())) {
            throw ForgeException.unauthorized("租户已停用，请联系管理员");
        }
        return tenant;
    }

    public record TenantRef(UUID id, String code, String status, String idpIssuer, String idpClientId) {
    }

    private record CachedTenant(TenantRef tenant, long expiresAt) {
    }
}

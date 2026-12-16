package com.forge.common.auth;

import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * 会话令牌校验通过后的身份快照。
 *
 * <p>角色在登录时固化进令牌，权限点仍在业务侧实时校验；角色变更后需重新登录或等待令牌过期。
 */
public record SessionPrincipal(
        UUID tenantId,
        UUID userId,
        String sessionId,
        Set<String> roles,
        Set<String> scopes,
        String displayName,
        String email,
        String authMethod,
        Instant expiresAt) {

    public TenantContext toTenantContext(String traceId) {
        return new TenantContext(tenantId, userId, sessionId, roles, scopes, IsolationLevel.L0, traceId,
                displayName, email, authMethod);
    }
}

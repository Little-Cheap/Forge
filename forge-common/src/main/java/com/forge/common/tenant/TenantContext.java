package com.forge.common.tenant;

import java.util.Set;
import java.util.UUID;

/**
 * 一次请求/任务内的租户身份。所有下游调用、队列消息、SQL 会话变量都必须能追溯到这里。
 */
public record TenantContext(
        UUID tenantId,
        UUID userId,
        String sessionId,
        Set<String> roles,
        Set<String> scopes,
        IsolationLevel isolationLevel,
        String traceId) {

    public TenantContext {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
        isolationLevel = isolationLevel == null ? IsolationLevel.L0 : isolationLevel;
    }

    public boolean hasRole(String role) {
        return roles.contains(role);
    }
}

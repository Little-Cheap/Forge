package com.forge.contracts.identity;

import java.util.Set;
import java.util.UUID;

/** GET /api/v1/me：当前身份、租户、角色与登录方式。 */
public record MeResponse(
        UUID tenantId,
        String tenantCode,
        String tenantName,
        UUID userId,
        String displayName,
        String email,
        Set<String> roles,
        Set<String> scopes,
        String env,
        String authMode,
        String authMethod) {
}

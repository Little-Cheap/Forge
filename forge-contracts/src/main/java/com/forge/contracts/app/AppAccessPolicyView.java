package com.forge.contracts.app;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** 应用访问策略：private 仅负责人/管理员；roles 需角色交集；tenant 允许同租户成员。 */
public record AppAccessPolicyView(
        UUID appId,
        String visibility,
        List<String> roles,
        boolean allowAnonymous,
        UUID updatedBy,
        OffsetDateTime updatedAt) {
}

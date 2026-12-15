package com.forge.contracts.tenant;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 租户视图。控制面只暴露必要字段，避免把内部配置透出。 */
public record TenantView(
        UUID id,
        String code,
        String name,
        String status,
        String isolationLevel,
        String region,
        String plan,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}

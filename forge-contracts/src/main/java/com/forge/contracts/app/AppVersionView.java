package com.forge.contracts.app;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 不可变版本的视图。spec 为 forge/v1 应用定义，draft 版本允许更新，发布后只读。 */
public record AppVersionView(
        UUID id,
        UUID appId,
        int version,
        String status,
        String schemaVersion,
        Map<String, Object> spec,
        String bundleDigest,
        String changelog,
        UUID createdBy,
        OffsetDateTime createdAt,
        OffsetDateTime publishedAt,
        List<AppTriggerView> triggers) {
}

package com.forge.contracts.app;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 应用列表项。latestVersion 为最新草稿/发布版本号，便于控制台展示。 */
public record AppView(
        UUID id,
        String key,
        String name,
        String description,
        String templateKey,
        String status,
        UUID ownerId,
        Integer latestVersion,
        String latestVersionStatus,
        int deploymentCount,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}

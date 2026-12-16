package com.forge.api.app;

import java.time.OffsetDateTime;
import java.util.UUID;

/** cp.app* 的数据库行，仅包内使用；JSONB 字段保留原始字符串，由服务层解析。 */
final class AppRows {

    private AppRows() {
    }

    record AppRow(
            UUID id,
            UUID tenantId,
            String key,
            String name,
            String description,
            String templateKey,
            UUID ownerId,
            String status,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            Integer latestVersion,
            String latestVersionStatus,
            int deploymentCount) {
    }

    record VersionRow(
            UUID id,
            UUID appId,
            int version,
            String spec,
            String schemaVersion,
            String bundleDigest,
            String status,
            String changelog,
            UUID createdBy,
            OffsetDateTime createdAt,
            OffsetDateTime publishedAt) {
    }

    record DeploymentRow(
            UUID id,
            UUID appId,
            UUID appVersionId,
            int version,
            String environment,
            String driver,
            String unitRef,
            String accessUrl,
            String status,
            String health,
            String runtime,
            String failureReason,
            UUID previousId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    record TriggerRow(
            UUID id,
            UUID appId,
            UUID appVersionId,
            String type,
            String key,
            String config,
            boolean enabled) {
    }

    record RouteRow(
            UUID id,
            UUID appId,
            UUID deploymentId,
            String environment,
            String path,
            String accessUrl,
            String status,
            OffsetDateTime updatedAt) {
    }

    record PolicyRow(
            UUID id,
            UUID appId,
            String visibility,
            String[] roles,
            boolean allowAnonymous,
            UUID updatedBy,
            OffsetDateTime updatedAt) {
    }

    record AgentRefRow(UUID id, String status, Integer publishedVersion) {
    }
}

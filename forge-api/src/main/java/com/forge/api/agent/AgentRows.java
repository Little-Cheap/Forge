package com.forge.api.agent;

import java.time.OffsetDateTime;
import java.util.UUID;

/** cp.agent / cp.agent_version 的查询行。 */
public final class AgentRows {

    private AgentRows() {
    }

    public record AgentRow(
            UUID id,
            UUID tenantId,
            String key,
            String name,
            String description,
            UUID ownerId,
            UUID currentVersionId,
            String visibility,
            String status,
            String templateKey,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            Integer currentVersion,
            String currentVersionStatus,
            String currentSpec,
            Integer publishedVersion) {
    }

    public record VersionRow(
            UUID id,
            UUID agentId,
            int version,
            String spec,
            String status,
            String changelog,
            UUID createdBy,
            OffsetDateTime createdAt,
            OffsetDateTime publishedAt) {
    }

    public record AgentRefRow(
            UUID id,
            String key,
            String name,
            String status,
            UUID publishedVersionId,
            Integer publishedVersion,
            String publishedSpec) {
    }
}

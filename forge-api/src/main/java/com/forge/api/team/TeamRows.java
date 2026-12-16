package com.forge.api.team;

import java.time.OffsetDateTime;
import java.util.UUID;

/** cp.team / cp.team_member 的查询行。 */
public final class TeamRows {

    private TeamRows() {
    }

    public record TeamRow(
            UUID id,
            UUID tenantId,
            String key,
            String name,
            String description,
            String topology,
            String spec,
            int version,
            String status,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record MemberRow(
            UUID teamId,
            UUID agentId,
            String role,
            String delegation,
            int maxConcurrency,
            int memberOrder,
            String agentKey,
            String agentName,
            String agentStatus,
            UUID publishedVersionId,
            Integer publishedVersion,
            String publishedSpec) {
    }
}

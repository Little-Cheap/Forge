package com.forge.contracts.team;

import java.time.OffsetDateTime;
import java.util.List;

/** 团队视图：supervisor 含协调者，pipeline 成员按阶段顺序返回。 */
public record TeamView(
        String id,
        String key,
        String name,
        String description,
        String topology,
        String status,
        Integer version,
        String coordinatorAgentId,
        String coordinatorAgentName,
        List<TeamMemberView> members,
        Integer maxWallClockSeconds,
        Integer maxTokensPerRun,
        String synthesisStrategy,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}

package com.forge.contracts.team;

/** 团队成员视图：包含 Agent 状态与已发布版本号，便于编排前校验。 */
public record TeamMemberView(
        String agentId,
        String agentKey,
        String agentName,
        String role,
        String delegation,
        Integer maxConcurrency,
        String agentStatus,
        Integer publishedVersion) {
}

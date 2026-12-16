package com.forge.contracts.team;

import com.forge.contracts.agent.AgentDefinitionView;

/** 团队成员定义：角色、委派方式、并发与 Agent 快照。 */
public record TeamMemberDefinitionView(
        AgentDefinitionView agent,
        String role,
        String delegation,
        Integer maxConcurrency,
        Integer order) {
}

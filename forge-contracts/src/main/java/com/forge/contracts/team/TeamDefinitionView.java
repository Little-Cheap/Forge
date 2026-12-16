package com.forge.contracts.team;

import com.forge.contracts.agent.AgentDefinitionView;
import java.util.List;
import java.util.Map;

/** 运行时读取的团队定义（内部接口），成员均带已发布 Agent 快照。 */
public record TeamDefinitionView(
        String id,
        String key,
        String name,
        String topology,
        Integer version,
        AgentDefinitionView coordinator,
        List<TeamMemberDefinitionView> members,
        Map<String, Object> spec) {
}

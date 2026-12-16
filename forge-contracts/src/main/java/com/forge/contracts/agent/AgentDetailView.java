package com.forge.contracts.agent;

import java.util.List;

/** Agent 详情：摘要 + 版本历史。 */
public record AgentDetailView(AgentView agent, List<AgentVersionView> versions) {
}

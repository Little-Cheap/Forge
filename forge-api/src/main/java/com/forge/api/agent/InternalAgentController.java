package com.forge.api.agent;

import com.forge.api.team.TeamService;
import com.forge.contracts.agent.AgentDefinitionView;
import com.forge.contracts.team.TeamDefinitionView;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 运行时读取已发布 Agent / Team 定义的内部接口。
 * 令牌校验与租户上下文由 WebConfig 拦截器完成，仍受 RLS 约束。
 */
@RestController
@RequestMapping("/internal/v1")
public class InternalAgentController {

    private final TeamService teamService;

    public InternalAgentController(TeamService teamService) {
        this.teamService = teamService;
    }

    @GetMapping("/agents/{agentId}/definition")
    public AgentDefinitionView agentDefinition(@PathVariable UUID agentId) {
        return teamService.agentDefinition(agentId);
    }

    @GetMapping("/teams/{teamId}/definition")
    public TeamDefinitionView teamDefinition(@PathVariable UUID teamId) {
        return teamService.definition(teamId);
    }
}

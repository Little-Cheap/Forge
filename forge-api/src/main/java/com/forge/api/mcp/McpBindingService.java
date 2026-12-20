package com.forge.api.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.api.agent.AgentRows;
import com.forge.api.agent.AgentSpec;
import com.forge.api.agent.AgentTeamStore;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.mcp.McpDtos.ToolBindingView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 运行时读取 Agent 已发布工具绑定。运行时只拿端点、策略、凭据引用与 schema，
 * 不直连 cp schema，也拿不到凭据明文。
 */
@Service
public class McpBindingService {

    private final AgentTeamStore agentStore;
    private final McpStore mcpStore;
    private final McpToolPolicyService policies;
    private final ObjectMapper json;

    public McpBindingService(AgentTeamStore agentStore, McpStore mcpStore,
                             McpToolPolicyService policies, ObjectMapper json) {
        this.agentStore = agentStore;
        this.mcpStore = mcpStore;
        this.policies = policies;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<ToolBindingView> bindings(TenantContext tenant, UUID agentId, UUID teamId) {
        AgentRows.AgentRefRow agent = agentStore.findAgentRef(agentId);
        if (agent == null || agent.publishedSpec() == null) {
            throw ForgeException.notFound("AGENT_VERSION_NOT_PUBLISHED", "Agent 不存在或尚未发布");
        }
        Map<String, Object> document = readMap(agent.publishedSpec());
        Map<String, Object> spec = AgentSpec.asMap(document.get("spec"));
        List<ToolBindingView> result = new ArrayList<>();
        for (Map<String, Object> toolRef : AgentSpec.asListOfMaps(spec.get("tools"))) {
            String ref = String.valueOf(toolRef.get("ref"));
            if (ref.startsWith("mcp:")) {
                // Agent 定义使用 mcp:server.tool；工具目录/策略使用 mcp.server.tool。
                result.add(binding(tenant, agentId, teamId, "mcp." + ref.substring("mcp:".length())));
            } else if (ref.startsWith("mcp.")) {
                result.add(binding(tenant, agentId, teamId, ref));
            }
        }
        return result;
    }

    /**
     * 工作流步骤按工具引用解析绑定：不依赖 Agent 声明，仍复用租户级策略、风险底线、
     * 端点白名单与凭据引用，且无法绕过审批约束。
     */
    @Transactional(readOnly = true)
    public ToolBindingView bindingForWorkflow(TenantContext tenant, String toolRef) {
        if (toolRef == null || !toolRef.startsWith("mcp.")) {
            return unavailable(toolRef, "工具引用格式应为 mcp.serverKey.toolName");
        }
        return binding(tenant, null, null, toolRef);
    }

    private ToolBindingView binding(TenantContext tenant, UUID agentId, UUID teamId, String ref) {
        String remainder = ref.substring("mcp.".length());
        int separator = remainder.indexOf('.');
        if (separator <= 0) {
            return unavailable(ref, "工具引用格式应为 mcp.serverKey.toolName");
        }
        String serverKey = remainder.substring(0, separator);
        String toolName = remainder.substring(separator + 1);
        McpStore.ToolRow tool = mcpStore.findToolByServerKeyAndName(serverKey, toolName);
        if (tool == null) {
            return unavailable(ref, "工具不存在于当前租户工具目录");
        }
        McpStore.ServerRow server = mcpStore.findServer(tool.serverId());
        if (server == null) {
            return unavailable(ref, "MCP 服务不存在");
        }
        boolean serverEnabled = "published".equals(server.status()) || "deprecated".equals(server.status());
        McpToolPolicyService.Decision decision = policies.resolve(tenant,
                agentId == null ? null : agentId.toString(),
                teamId == null ? null : teamId.toString(), tool);
        String unavailable = null;
        if (!serverEnabled) {
            unavailable = "MCP 服务未发布或已停用";
        } else if (!tool.enabled()) {
            unavailable = "工具已停用";
        } else if (healthStatus(server).equals("unhealthy")) {
            unavailable = "MCP 服务健康检查不通过";
        }
        return new ToolBindingView(
                ref, server.id().toString(), server.key(), server.name(), server.transport(),
                server.endpoint(), server.authType(),
                server.secretRef(),
                tool.description(), readMap(tool.inputSchema()), readMap(tool.outputSchema()),
                tool.riskLevel(), tool.defaultPolicy(), decision.decision(), decision.constraints(),
                List.copyOf(List.of(server.allowedHosts())), readMap(server.limits()),
                readMap(server.health()), serverEnabled, tool.enabled(),
                "low".equals(tool.riskLevel()), unavailable);
    }

    private ToolBindingView unavailable(String ref, String reason) {
        return new ToolBindingView(ref, null, null, null, null, null, null, null, null,
                Map.of(), null, "critical", "deny", "deny", Map.of(), List.of(), Map.of(), Map.of(),
                false, false, false, reason);
    }

    private String healthStatus(McpStore.ServerRow server) {
        Map<String, Object> health = readMap(server.health());
        Object status = health.get("status");
        return status == null ? "unknown" : String.valueOf(status);
    }

    private Map<String, Object> readMap(String value) {
        if (value == null || value.isBlank()) {
            return Map.of();
        }
        try {
            return json.readValue(value, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception ex) {
            return Map.of();
        }
    }
}

package com.forge.api.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.tenant.TenantContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 工具三态策略解析。优先级：
 * 平台 critical deny > 租户 deny > Agent/团队 deny > Agent/团队 allow/approval > 租户 allow/approval > 风险默认。
 * 任一更高优先级 deny 生效即拒绝。
 */
@Service
public class McpToolPolicyService {

    private final McpStore store;
    private final ObjectMapper json;

    public McpToolPolicyService(McpStore store, ObjectMapper json) {
        this.store = store;
        this.json = json;
    }

    public record Decision(String decision, Map<String, Object> constraints, String reason) {
    }

    public Decision resolve(TenantContext tenant, String agentId, String teamId,
                            McpStore.ToolRow tool) {
        if ("critical".equals(tool.riskLevel())) {
            return new Decision("deny", Map.of(), "平台硬拒绝：critical 风险工具");
        }
        List<McpStore.PolicyRow> policies = store.findPolicies(tool.fullName());
        List<McpStore.PolicyRow> tenantPolicies = filter(policies, "tenant", tenant.tenantId().toString());
        List<McpStore.PolicyRow> agentPolicies = filter(policies, "agent", agentId);
        List<McpStore.PolicyRow> teamPolicies = filter(policies, "team", teamId);

        if (containsDecision(tenantPolicies, "deny")) {
            return new Decision("deny", merge(tenantPolicies), "租户策略拒绝");
        }
        if (containsDecision(agentPolicies, "deny")) {
            return new Decision("deny", merge(agentPolicies), "Agent 策略拒绝");
        }
        if (containsDecision(teamPolicies, "deny")) {
            return new Decision("deny", merge(teamPolicies), "团队策略拒绝");
        }
        for (List<McpStore.PolicyRow> group : List.of(agentPolicies, teamPolicies, tenantPolicies)) {
            for (McpStore.PolicyRow policy : group) {
                if ("allow".equals(policy.decision())) {
                    return applyRiskFloor(tool, policy.subjectType(),
                            merge(tenantPolicies, teamPolicies, group), policy.subjectType() + " 显式 allow");
                }
                if ("approval".equals(policy.decision())) {
                    return new Decision("approval", merge(tenantPolicies, teamPolicies, group),
                            policy.subjectType() + " 显式 approval");
                }
            }
        }
        return switch (tool.riskLevel() == null ? "medium" : tool.riskLevel()) {
            case "low" -> new Decision("allow", Map.of(), "低风险默认 allow");
            case "high" -> new Decision("approval", Map.of("requiredApprovals", 2),
                    "高风险默认 approval + 双人复核");
            default -> new Decision("approval", Map.of(), "默认 approval");
        };
    }

    /**
     * 显式 allow 不能绕过风险底线：high/critical 仍需 approval + 双人；
     * medium 只有租户级 allow 可以放开，Agent/团队 allow 仍需审批。
     */
    private Decision applyRiskFloor(McpStore.ToolRow tool, String subjectType,
                                    Map<String, Object> constraints, String reason) {
        String risk = tool.riskLevel() == null ? "medium" : tool.riskLevel();
        if ("high".equals(risk) || "critical".equals(risk)) {
            Map<String, Object> floored = new LinkedHashMap<>(constraints);
            int required = requiredApprovals(risk, constraints);
            floored.put("requiredApprovals", Math.max(2, required));
            return new Decision("approval", floored, reason + "，但高风险强制审批");
        }
        if ("medium".equals(risk) && !"tenant".equals(subjectType)) {
            return new Decision("approval", constraints, reason + "，但中风险 Agent/团队 allow 仍需审批");
        }
        return new Decision("allow", constraints, reason);
    }

    private List<McpStore.PolicyRow> filter(List<McpStore.PolicyRow> policies, String subjectType,
                                            String subjectId) {
        if (subjectId == null || subjectId.isBlank()) {
            return List.of();
        }
        List<McpStore.PolicyRow> result = new ArrayList<>();
        for (McpStore.PolicyRow policy : policies) {
            if (!subjectType.equals(policy.subjectType())) {
                continue;
            }
            if (subjectId.equals(policy.subjectId()) || "*".equals(policy.subjectId())
                    || (("tenant".equals(subjectType)) && policy.subjectId() == null)) {
                result.add(policy);
            }
        }
        return result;
    }

    private boolean containsDecision(List<McpStore.PolicyRow> policies, String decision) {
        return policies.stream().anyMatch(policy -> decision.equals(policy.decision()));
    }

    @SafeVarargs
    private final Map<String, Object> merge(List<McpStore.PolicyRow>... groups) {
        Map<String, Object> merged = new LinkedHashMap<>();
        for (List<McpStore.PolicyRow> group : groups) {
            for (McpStore.PolicyRow policy : group) {
                merged.putAll(readMap(policy.constraints()));
            }
        }
        return merged;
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

    public static int requiredApprovals(String riskLevel, Map<String, Object> constraints) {
        Object configured = constraints == null ? null : constraints.get("requiredApprovals");
        if (configured instanceof Number number) {
            return Math.max(1, Math.min(3, number.intValue()));
        }
        return "high".equals(riskLevel) || "critical".equals(riskLevel) ? 2 : 1;
    }

    public static List<String> approverRoles(Map<String, Object> constraints) {
        if (constraints == null) {
            return List.of();
        }
        Object value = constraints.get("approvers");
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf)
                    .map(item -> item.startsWith("role:") ? item.substring(5) : item)
                    .toList();
        }
        return List.of();
    }
}

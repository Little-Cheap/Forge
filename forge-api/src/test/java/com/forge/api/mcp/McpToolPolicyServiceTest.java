package com.forge.api.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.tenant.TenantContext;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class McpToolPolicyServiceTest {

    private final McpStore store = mock(McpStore.class);
    private final McpToolPolicyService service = new McpToolPolicyService(store, new ObjectMapper());
    private final TenantContext tenant = new TenantContext(
            UUID.fromString("018f0000-0000-7000-8000-000000000001"),
            UUID.fromString("018f0000-0000-7000-8000-000000000101"),
            null, Set.of("tenant_admin"), Set.of(), null, null);

    @Test
    void highRiskDefaultsToTwoApprovers() {
        when(store.findPolicies("mcp.crm.delete_customer")).thenReturn(List.of());
        McpToolPolicyService.Decision decision = service.resolve(tenant, null, null, tool("high"));
        assertThat(decision.decision()).isEqualTo("approval");
        assertThat(decision.constraints()).containsEntry("requiredApprovals", 2);
    }

    @Test
    void tenantDenyWinsOverAgentAllow() {
        when(store.findPolicies("mcp.crm.delete_customer")).thenReturn(List.of(
                policy("tenant", tenant.tenantId().toString(), "deny"),
                policy("agent", "018f0000-0000-7000-8000-0000000000aa", "allow")));
        McpToolPolicyService.Decision decision = service.resolve(tenant,
                "018f0000-0000-7000-8000-0000000000aa", null, tool("high"));
        assertThat(decision.decision()).isEqualTo("deny");
    }

    @Test
    void agentDenyWinsOverDefaultApproval() {
        when(store.findPolicies("mcp.crm.delete_customer")).thenReturn(List.of(
                policy("agent", "018f0000-0000-7000-8000-0000000000aa", "deny")));
        McpToolPolicyService.Decision decision = service.resolve(tenant,
                "018f0000-0000-7000-8000-0000000000aa", null, tool("medium"));
        assertThat(decision.decision()).isEqualTo("deny");
    }

    @Test
    void agentAllowCannotBypassHighRiskApproval() {
        when(store.findPolicies("mcp.crm.delete_customer")).thenReturn(List.of(
                policy("agent", "018f0000-0000-7000-8000-0000000000aa", "allow")));
        McpToolPolicyService.Decision decision = service.resolve(tenant,
                "018f0000-0000-7000-8000-0000000000aa", null, tool("high"));
        assertThat(decision.decision()).isEqualTo("approval");
        assertThat(decision.constraints()).containsEntry("requiredApprovals", 2);
    }

    private McpStore.ToolRow tool(String risk) {
        return new McpStore.ToolRow(
                UUID.randomUUID(), UUID.randomUUID(), "crm", tenant.tenantId(),
                "delete_customer", "删除客户", "{}", null, risk, "approval", "hash", "[]",
                true, OffsetDateTime.now());
    }

    private McpStore.PolicyRow policy(String type, String subjectId, String decision) {
        return new McpStore.PolicyRow(UUID.randomUUID(), tenant.tenantId(), type, subjectId,
                "mcp.crm.delete_customer", decision, "{}", OffsetDateTime.now(), OffsetDateTime.now());
    }
}

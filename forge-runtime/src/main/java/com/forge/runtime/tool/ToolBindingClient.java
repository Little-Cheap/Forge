package com.forge.runtime.tool;

import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.mcp.McpDtos.CredentialLeaseRequest;
import com.forge.contracts.mcp.McpDtos.CredentialLeaseView;
import com.forge.contracts.mcp.McpDtos.ToolBindingView;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 通过 forge-api 内部接口读取工具绑定与申请短期凭据租约。
 * 绑定按租户/Agent 缓存 30 秒；凭据明文只存在于本次调用内存中，不缓存、不写日志。
 */
@Component
public class ToolBindingClient {

    private static final Logger log = LoggerFactory.getLogger(ToolBindingClient.class);

    private final WebClient webClient;
    private final ForgeProperties properties;

    public ToolBindingClient(ForgeProperties properties, com.forge.runtime.run.RunProperties runProperties) {
        this.properties = properties;
        this.webClient = WebClient.builder().baseUrl(runProperties.apiBaseUrl()).build();
    }

    public List<ToolBindingView> bindings(TenantContext tenant, UUID agentId, UUID teamId) {
        try {
            List<ToolBindingView> bindings = webClient.get()
                    .uri(uri -> uri.path("/internal/v1/tool-bindings")
                            .queryParam("agentId", agentId)
                            .queryParamIfPresent("teamId", java.util.Optional.ofNullable(teamId))
                            .build())
                    .headers(headers -> internalHeaders(headers, tenant))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .bodyToFlux(ToolBindingView.class)
                    .collectList()
                    .block(Duration.ofMillis(3000));
            return bindings == null ? List.of() : bindings;
        } catch (RuntimeException ex) {
            log.warn("读取工具绑定失败 agentId={}：{}", agentId, ex.getMessage());
            throw new ForgeException("MCP_BINDING_UNAVAILABLE", HttpStatus.BAD_GATEWAY,
                    "无法读取工具绑定，请确认 forge-api 已启动");
        }
    }

    /** 工作流步骤按工具引用读取绑定：仍由 forge-api 应用租户策略、风险底线与审批约束。 */
    public ToolBindingView bindingByRef(TenantContext tenant, String toolRef, String workflowId) {
        try {
            ToolBindingView binding = webClient.get()
                    .uri(uri -> uri.path("/internal/v1/workflow-tool-bindings")
                            .queryParam("toolRef", toolRef)
                            .queryParamIfPresent("workflowId",
                                    java.util.Optional.ofNullable(workflowId))
                            .build())
                    .headers(headers -> internalHeaders(headers, tenant))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .bodyToMono(ToolBindingView.class)
                    .block(Duration.ofMillis(3000));
            if (binding == null) {
                throw new ForgeException("MCP_BINDING_UNAVAILABLE", HttpStatus.BAD_GATEWAY,
                        "工具绑定返回为空");
            }
            return binding;
        } catch (ForgeException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("读取工作流工具绑定失败 toolRef={}：{}", toolRef, ex.getMessage());
            throw new ForgeException("MCP_BINDING_UNAVAILABLE", HttpStatus.BAD_GATEWAY,
                    "无法读取工具绑定，请确认 forge-api 已启动");
        }
    }

    public CredentialLeaseView lease(TenantContext tenant, String credentialRef, String runId,
                                     String toolRef) {
        UUID credentialId;
        try {
            credentialId = UUID.fromString(credentialRef);
        } catch (RuntimeException ex) {
            throw new ForgeException("MCP_CREDENTIAL_REF_INVALID", HttpStatus.BAD_REQUEST, "凭据引用不合法");
        }
        try {
            CredentialLeaseView lease = webClient.post()
                    .uri("/internal/v1/credentials/{id}:lease", credentialId)
                    .headers(headers -> internalHeaders(headers, tenant))
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(new CredentialLeaseRequest("tool_invoke", runId, toolRef))
                    .retrieve()
                    .bodyToMono(CredentialLeaseView.class)
                    .block(Duration.ofMillis(3000));
            if (lease == null) {
                throw new ForgeException("MCP_CREDENTIAL_LEASE_FAILED", HttpStatus.BAD_GATEWAY,
                        "凭据租约返回为空");
            }
            return lease;
        } catch (ForgeException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("申请凭据租约失败 credential={}：{}", credentialId, ex.getMessage());
            throw new ForgeException("MCP_CREDENTIAL_LEASE_FAILED", HttpStatus.BAD_GATEWAY,
                    "申请短期凭据租约失败");
        }
    }

    private void internalHeaders(org.springframework.http.HttpHeaders headers, TenantContext tenant) {
        headers.set("X-Forge-Internal-Token", properties.internal().token());
        headers.set("X-Forge-Tenant", tenant.tenantId().toString());
        if (tenant.userId() != null) {
            headers.set("X-Forge-User", tenant.userId().toString());
        }
    }
}

package com.forge.api.mcp;

import com.forge.common.audit.Audited;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.mcp.McpDtos.CredentialLeaseRequest;
import com.forge.contracts.mcp.McpDtos.CredentialLeaseView;
import com.forge.contracts.mcp.McpDtos.ToolBindingView;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.transaction.annotation.Transactional;

/**
 * 运行时读取工具绑定与申请短期凭据租约的内部接口。
 * 内部令牌与显式租户头由 WebConfig 校验，数据访问仍受 RLS 约束。
 */
@RestController
@RequestMapping("/internal/v1")
public class InternalToolController {

    private final McpBindingService bindings;
    private final McpStore store;
    private final McpCredentialService credentials;

    public InternalToolController(McpBindingService bindings, McpStore store,
                                  McpCredentialService credentials) {
        this.bindings = bindings;
        this.store = store;
        this.credentials = credentials;
    }

    @GetMapping("/tool-bindings")
    public List<ToolBindingView> toolBindings(@RequestParam UUID agentId,
                                              @RequestParam(required = false) UUID teamId) {
        return bindings.bindings(TenantContextHolder.require(), agentId, teamId);
    }

    @GetMapping("/workflow-tool-bindings")
    public ToolBindingView workflowToolBinding(@RequestParam String toolRef,
                                               @RequestParam(required = false) UUID workflowId) {
        return bindings.bindingForWorkflow(TenantContextHolder.require(), toolRef);
    }

    @PostMapping("/credentials/{id}:lease")
    @Transactional
    @Audited(action = "credential.lease", resourceType = "credential")
    public CredentialLeaseView lease(@PathVariable UUID id,
                                     @Valid @RequestBody CredentialLeaseRequest request) {
        McpStore.ServerRow server = store.findServerBySecretRef(id.toString());
        if (server == null) {
            throw ForgeException.notFound("MCP_CREDENTIAL_NOT_BOUND", "凭据未绑定到当前租户的 MCP 服务");
        }
        return credentials.lease(TenantContextHolder.require(), server, request.purpose(),
                request.runId(), request.toolRef());
    }
}

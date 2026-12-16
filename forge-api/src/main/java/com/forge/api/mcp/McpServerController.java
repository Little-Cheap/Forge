package com.forge.api.mcp;

import com.forge.common.audit.Audited;
import com.forge.contracts.mcp.McpDtos.CreateMcpServerRequest;
import com.forge.contracts.mcp.McpDtos.McpServerView;
import com.forge.contracts.mcp.McpDtos.McpToolView;
import com.forge.contracts.mcp.McpDtos.ToolPolicyView;
import com.forge.contracts.mcp.McpDtos.UpdateMcpServerRequest;
import com.forge.contracts.mcp.McpDtos.UpdateMcpToolRequest;
import com.forge.contracts.mcp.McpDtos.UpsertToolPolicyRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** MCP 服务注册、工具目录、策略管理控制面接口。所有写操作走审计切面。 */
@RestController
@RequestMapping("/api/v1")
public class McpServerController {

    private final McpServerService service;

    public McpServerController(McpServerService service) {
        this.service = service;
    }

    @GetMapping("/mcp-servers")
    public List<McpServerView> list() {
        return service.list();
    }

    @PostMapping("/mcp-servers")
    @Audited(action = "mcp.server.create", resourceType = "mcp_server")
    public ResponseEntity<McpServerView> create(@Valid @RequestBody CreateMcpServerRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(request));
    }

    @GetMapping("/mcp-servers/{id}")
    public McpServerView detail(@PathVariable UUID id) {
        return service.detail(id);
    }

    @PatchMapping("/mcp-servers/{id}")
    @Audited(action = "mcp.server.update", resourceType = "mcp_server")
    public McpServerView update(@PathVariable UUID id,
                                @Valid @RequestBody UpdateMcpServerRequest request) {
        return service.update(id, request);
    }

    @PostMapping("/mcp-servers/{id}:discover")
    @Audited(action = "mcp.server.discover", resourceType = "mcp_server")
    public McpServerView discover(@PathVariable UUID id) {
        return service.discover(id);
    }

    @PostMapping("/mcp-servers/{id}:refresh")
    @Audited(action = "mcp.server.refresh", resourceType = "mcp_server")
    public McpServerView refresh(@PathVariable UUID id) {
        return service.discover(id);
    }

    @PostMapping("/mcp-servers/{id}:test")
    @Audited(action = "mcp.server.test", resourceType = "mcp_server")
    public McpServerView test(@PathVariable UUID id) {
        return service.test(id);
    }

    @PostMapping("/mcp-servers/{id}:publish")
    @Audited(action = "mcp.server.publish", resourceType = "mcp_server")
    public McpServerView publish(@PathVariable UUID id) {
        return service.publish(id);
    }

    @PostMapping("/mcp-servers/{id}:enable")
    @Audited(action = "mcp.server.enable", resourceType = "mcp_server")
    public McpServerView enable(@PathVariable UUID id) {
        return service.enable(id);
    }

    @PostMapping("/mcp-servers/{id}:disable")
    @Audited(action = "mcp.server.disable", resourceType = "mcp_server")
    public McpServerView disable(@PathVariable UUID id) {
        return service.disable(id);
    }

    @GetMapping("/mcp-tools")
    public List<McpToolView> tools(@RequestParam(required = false) UUID serverId) {
        return service.tools(serverId);
    }

    @PatchMapping("/mcp-tools/{id}")
    @Audited(action = "mcp.tool.update", resourceType = "mcp_tool")
    public McpToolView updateTool(@PathVariable UUID id,
                                  @Valid @RequestBody UpdateMcpToolRequest request) {
        return service.updateTool(id, request);
    }

    @GetMapping("/tool-policies")
    public List<ToolPolicyView> policies() {
        return service.listPolicies();
    }

    @PostMapping("/tool-policies")
    @Audited(action = "tool.policy.upsert", resourceType = "tool_policy")
    public ToolPolicyView upsertPolicy(@Valid @RequestBody UpsertToolPolicyRequest request) {
        return service.upsertPolicy(request);
    }

    @DeleteMapping("/tool-policies/{id}")
    @Audited(action = "tool.policy.delete", resourceType = "tool_policy")
    public ResponseEntity<Void> deletePolicy(@PathVariable UUID id) {
        service.deletePolicy(id);
        return ResponseEntity.noContent().build();
    }
}

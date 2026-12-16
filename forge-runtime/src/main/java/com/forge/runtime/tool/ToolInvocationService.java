package com.forge.runtime.tool;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.common.PageResponse;
import com.forge.contracts.mcp.McpDtos.ToolInvocationView;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 工具调用日志查询：只读，只返回脱敏参数摘要与结果预览。 */
@Service
public class ToolInvocationService {

    private static final int MAX_PAGE = 100;

    private final ToolInvocationRepository repository;
    private final ObjectMapper json;

    public ToolInvocationService(ToolInvocationRepository repository, ObjectMapper json) {
        this.repository = repository;
        this.json = json;
    }

    public PageResponse<ToolInvocationView> list(TenantContext tenant, String status, String toolRef,
                                                 int page, int pageSize) {
        requireRead(tenant);
        int limit = Math.min(Math.max(pageSize, 1), MAX_PAGE);
        int safePage = Math.max(page, 1);
        List<ToolInvocationView> items = repository.list(tenant, status, toolRef, limit,
                        (safePage - 1) * limit)
                .stream().map(this::toView).toList();
        long total = repository.count(tenant, status, toolRef);
        String next = safePage * limit < total ? String.valueOf(safePage + 1) : null;
        return new PageResponse<>(items, next, total);
    }

    public ToolInvocationView detail(TenantContext tenant, UUID id) {
        requireRead(tenant);
        return repository.find(tenant, id).map(this::toView)
                .orElseThrow(() -> ForgeException.notFound("TOOL_INVOCATION_NOT_FOUND",
                        "调用记录不存在或不属于当前租户"));
    }

    private ToolInvocationView toView(ToolInvocationRepository.InvocationRow row) {
        return new ToolInvocationView(
                row.id().toString(), row.runId().toString(), row.stepKey(), row.toolRef(),
                row.serverKey(), row.toolName(), row.decision(),
                row.approvalId() == null ? null : row.approvalId().toString(), row.status(),
                row.argsDigest(), readMap(row.argsPreview()), row.resultPreview(), row.resultBytes(),
                row.retryCount(), row.latencyMs(), row.errorCode(), row.errorMessage(),
                row.requestedBy() == null ? null : row.requestedBy().toString(), row.createdAt(),
                row.finishedAt());
    }

    private void requireRead(TenantContext tenant) {
        if (!tenant.hasRole("tenant_admin") && !tenant.hasRole("tenant_owner")
                && !tenant.hasRole("tool_admin") && !tenant.hasRole("agent_developer")
                && !tenant.hasRole("operator") && !tenant.hasRole("approver")) {
            throw ForgeException.forbidden("需要工具治理、Agent 开发或审批角色才能查看调用日志");
        }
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

package com.forge.contracts.mcp;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * MCP 工具注册、策略、审批与调用日志的对外契约。
 *
 * <p>凭据只允许以掩码或引用形式出现；任何响应都不得返回明文 secret。
 */
public final class McpDtos {

    private McpDtos() {
    }

    public record McpServerView(
            String id,
            String key,
            String name,
            String transport,
            String endpoint,
            String authType,
            String secretRef,
            String secretMasked,
            Map<String, Object> authConfig,
            String riskLevel,
            String status,
            List<String> allowedHosts,
            Map<String, Object> limits,
            Map<String, Object> health,
            long toolCount,
            OffsetDateTime lastTestedAt,
            String lastError,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record CreateMcpServerRequest(
            @NotBlank(message = "服务 key 不能为空")
            @Pattern(regexp = "^[a-z][a-z0-9-]{1,31}$",
                    message = "服务 key 需为小写字母开头，仅含小写字母、数字与短横线，长度 2-32")
            String key,
            @NotBlank(message = "服务名称不能为空")
            @Size(max = 128, message = "服务名称不能超过 128 字")
            String name,
            @NotBlank(message = "transport 不能为空")
            @Pattern(regexp = "^(streamable_http|sse)$", message = "transport 只能是 streamable_http 或 sse")
            String transport,
            @NotBlank(message = "endpoint 不能为空")
            String endpoint,
            @NotBlank(message = "authType 不能为空")
            @Pattern(regexp = "^(none|bearer|api_key|oauth2_client_credentials)$",
                    message = "authType 只能是 none/bearer/api_key/oauth2_client_credentials")
            String authType,
            String secret,
            Map<String, Object> authConfig,
            String riskLevel,
            List<String> allowedHosts,
            Map<String, Object> limits,
            Boolean discoverOnCreate) {
    }

    public record UpdateMcpServerRequest(
            @Size(max = 128, message = "服务名称不能超过 128 字")
            String name,
            @Pattern(regexp = "^(streamable_http|sse)$", message = "transport 只能是 streamable_http 或 sse")
            String transport,
            String endpoint,
            @Pattern(regexp = "^(none|bearer|api_key|oauth2_client_credentials)$",
                    message = "authType 只能是 none/bearer/api_key/oauth2_client_credentials")
            String authType,
            String secret,
            Map<String, Object> authConfig,
            String riskLevel,
            List<String> allowedHosts,
            Map<String, Object> limits) {
    }

    public record McpToolView(
            String id,
            String serverId,
            String serverKey,
            String name,
            String fullName,
            String description,
            Map<String, Object> inputSchema,
            Map<String, Object> outputSchema,
            String riskLevel,
            String defaultPolicy,
            String schemaHash,
            List<String> schemaWarnings,
            boolean enabled,
            OffsetDateTime createdAt) {
    }

    public record UpdateMcpToolRequest(
            @Size(max = 1024, message = "工具描述不能超过 1024 字")
            String description,
            @Pattern(regexp = "^(low|medium|high|critical)$", message = "风险等级不合法")
            String riskLevel,
            @Pattern(regexp = "^(allow|approval|deny)$", message = "默认策略不合法")
            String defaultPolicy,
            Boolean enabled) {
    }

    public record ToolPolicyView(
            String id,
            String subjectType,
            String subjectId,
            String toolRef,
            String decision,
            Map<String, Object> constraints,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record UpsertToolPolicyRequest(
            @NotBlank(message = "subjectType 不能为空")
            @Pattern(regexp = "^(tenant|agent|team|user|role)$", message = "subjectType 不合法")
            String subjectType,
            String subjectId,
            @NotBlank(message = "toolRef 不能为空")
            String toolRef,
            @NotBlank(message = "decision 不能为空")
            @Pattern(regexp = "^(allow|approval|deny)$", message = "decision 只能是 allow/approval/deny")
            String decision,
            Map<String, Object> constraints) {
    }

    /** 运行时获取的工具绑定：包含已解析决策、MCP 端点与凭据引用，但不含凭据明文。 */
    public record ToolBindingView(
            String toolRef,
            String serverId,
            String serverKey,
            String serverName,
            String transport,
            String endpoint,
            String authType,
            String credentialRef,
            String description,
            Map<String, Object> inputSchema,
            Map<String, Object> outputSchema,
            String riskLevel,
            String defaultPolicy,
            String decision,
            Map<String, Object> constraints,
            List<String> allowedHosts,
            Map<String, Object> limits,
            Map<String, Object> health,
            boolean serverEnabled,
            boolean toolEnabled,
            boolean idempotent,
            String unavailableReason) {
    }

    public record CredentialLeaseRequest(
            @NotBlank(message = "purpose 不能为空") String purpose,
            String runId,
            String toolRef) {
    }

    /** 短期凭据租约：material 只返回一次，禁止落日志。 */
    public record CredentialLeaseView(
            String leaseId,
            String credentialId,
            String expiresAt,
            String type,
            String material,
            String headerName,
            Map<String, String> headers) {
    }

    public record ApprovalDecisionView(
            String id,
            String approvalId,
            String approverId,
            String approverName,
            String decision,
            String comment,
            OffsetDateTime createdAt) {
    }

    public record ApprovalView(
            String id,
            String runId,
            String toolRef,
            String serverKey,
            String toolName,
            String riskLevel,
            String status,
            int requiredApprovals,
            int approvedCount,
            List<String> approverRoles,
            String requestedBy,
            String decidedBy,
            OffsetDateTime expiresAt,
            OffsetDateTime decidedAt,
            String comment,
            Map<String, Object> argsPreview,
            List<ApprovalDecisionView> decisions,
            boolean canApprove,
            OffsetDateTime createdAt,
            String targetType) {
    }

    public record ApprovalDecisionRequest(
            @NotBlank(message = "decision 不能为空")
            @Pattern(regexp = "^(APPROVE|REJECT|approve|reject)$", message = "decision 只能是 APPROVE 或 REJECT")
            String decision,
            @Size(max = 500, message = "审批意见不能超过 500 字")
            String comment) {
    }

    public record ToolInvocationView(
            String id,
            String runId,
            String stepKey,
            String toolRef,
            String serverKey,
            String toolName,
            String decision,
            String approvalId,
            String status,
            String argsDigest,
            Map<String, Object> argsPreview,
            String resultPreview,
            Integer resultBytes,
            int retryCount,
            Integer latencyMs,
            String errorCode,
            String errorMessage,
            String requestedBy,
            OffsetDateTime createdAt,
            OffsetDateTime finishedAt) {
    }
}

package com.forge.runtime.approval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.common.PageResponse;
import com.forge.contracts.mcp.McpDtos.ApprovalDecisionRequest;
import com.forge.contracts.mcp.McpDtos.ApprovalDecisionView;
import com.forge.contracts.mcp.McpDtos.ApprovalView;
import com.forge.runtime.run.RunRepository;
import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.audit.AuditClient;
import com.forge.runtime.workflow.WorkflowRunRepository;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 四眼审批：高风险工具默认需要两名不同审批人；发起人不能自批。
 * 决策只对当前 tool_invocation 有效，超时自动拒绝，Run 从 waiting_approval 恢复。
 */
@Service
public class ApprovalService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);
    private static final int MAX_PAGE = 100;

    private final ApprovalRepository repository;
    private final RunRepository runRepository;
    private final WorkflowRunRepository workflowRunRepository;
    private final AuditClient auditClient;
    private final ObjectMapper json;

    public ApprovalService(ApprovalRepository repository, RunRepository runRepository,
                           WorkflowRunRepository workflowRunRepository, AuditClient auditClient,
                           ObjectMapper json) {
        this.repository = repository;
        this.runRepository = runRepository;
        this.workflowRunRepository = workflowRunRepository;
        this.auditClient = auditClient;
        this.json = json;
    }

    public record Created(UUID approvalId, OffsetDateTime expiresAt) {
    }

    public Created create(TenantContext tenant, UUID runId, String toolCallId, String toolRef,
                          String serverKey, String toolName, String riskLevel, int requiredApprovals,
                          List<String> approverRoles, Map<String, Object> argsPreview, String argsDigest,
                          Map<String, Object> constraints, UUID agentId, UUID teamId) {
        int expirySeconds = intValue(constraints.get("expirySeconds"), 1800);
        expirySeconds = Math.max(60, Math.min(86400, expirySeconds));
        UUID approvalId = UUID.randomUUID();
        OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(expirySeconds);
        UUID requestedBy = tenant.userId() == null ? new UUID(0L, 0L) : tenant.userId();
        repository.insert(tenant, approvalId, runId, toolCallId, toolRef, argsDigest,
                write(argsPreview), riskLevel, requiredApprovals, approverRoles, requestedBy,
                expiresAt, serverKey, toolName, agentId, teamId, write(constraints), "run");
        boolean waiting = runRepository.transition(tenant, runId, "running", "waiting_approval",
                "APPROVAL_REQUIRED", "工具调用等待人工审批", "run.waiting",
                Map.of("reason", "approval", "approvalId", approvalId.toString(), "toolRef", toolRef));
        if (!waiting) {
            throw new ForgeException("RUN_NOT_WAITING", HttpStatus.CONFLICT,
                    "Run 状态已变化，无法创建审批");
        }
        runRepository.appendRunEvent(tenant, runId, "tool.call.approval_required",
                Map.of("approvalId", approvalId.toString(), "toolRef", toolRef,
                        "riskLevel", riskLevel, "expiresAt", expiresAt.toString(),
                        "requiredApprovals", requiredApprovals));
        return new Created(approvalId, expiresAt);
    }

    /**
     * 工作流审批：人工审批节点或工作流内工具调用统一写入 rt.approval，
     * 由审批队列展示与决策；创建后工作流 Run 从 running 进入 waiting_approval。
     */
    public Created createForWorkflow(TenantContext tenant, UUID workflowRunId, String stepKey,
                                     String toolRef, String serverKey, String toolName,
                                     String riskLevel, int requiredApprovals, List<String> approverRoles,
                                     Map<String, Object> argsPreview, String argsDigest,
                                     Map<String, Object> constraints) {
        Map<String, Object> safeConstraints = constraints == null ? Map.of() : constraints;
        int expirySeconds = intValue(safeConstraints.get("expirySeconds"), 1800);
        expirySeconds = Math.max(60, Math.min(86400, expirySeconds));
        UUID approvalId = UUID.randomUUID();
        OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(expirySeconds);
        UUID requestedBy = tenant.userId() == null ? new UUID(0L, 0L) : tenant.userId();
        repository.insert(tenant, approvalId, workflowRunId, stepKey, toolRef, argsDigest,
                write(argsPreview), riskLevel, requiredApprovals, approverRoles, requestedBy,
                expiresAt, serverKey, toolName, null, null, write(safeConstraints), "workflow");
        boolean waiting = workflowRunRepository.transition(tenant, workflowRunId, "running",
                "waiting_approval", "APPROVAL_REQUIRED", "工作流等待人工审批", "workflow.waiting_approval",
                Map.of("approvalId", approvalId.toString(), "toolRef", toolRef,
                        "stepKey", stepKey == null ? "" : stepKey));
        if (!waiting) {
            repository.markExpired(tenant, approvalId);
            throw new ForgeException("WORKFLOW_NOT_WAITING", HttpStatus.CONFLICT,
                    "工作流运行状态已变化，无法创建审批");
        }
        workflowRunRepository.appendEvent(tenant, workflowRunId, "workflow.approval.requested",
                Map.of("approvalId", approvalId.toString(), "toolRef", toolRef,
                        "riskLevel", riskLevel, "expiresAt", expiresAt.toString(),
                        "requiredApprovals", requiredApprovals));
        return new Created(approvalId, expiresAt);
    }

    /** 工作流等待审批结论；审批通过/拒绝、超时或取消都会结束等待。 */
    public boolean awaitForWorkflow(TenantContext tenant, UUID approvalId, UUID workflowRunId,
                                    int timeoutSeconds) {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            ApprovalRepository.ApprovalRow row = repository.find(tenant, approvalId).orElse(null);
            if (row == null) {
                return false;
            }
            if ("approved".equals(row.status())) {
                return true;
            }
            if (!"pending".equals(row.status())) {
                return false;
            }
            if (row.expiresAt().isBefore(OffsetDateTime.now(ZoneOffset.UTC))) {
                repository.markExpired(tenant, approvalId);
                closeWorkflowWaiting(tenant, workflowRunId, approvalId, "expired");
                return false;
            }
            WorkflowRunRepository.RunRow run = workflowRunRepository.findRun(tenant, workflowRunId)
                    .orElse(null);
            if (run == null || "canceled".equals(run.status()) || run.cancelRequested()) {
                closeWorkflowWaiting(tenant, workflowRunId, approvalId, "canceled");
                return false;
            }
            try {
                Thread.sleep(500L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                closeWorkflowWaiting(tenant, workflowRunId, approvalId, "interrupted");
                return false;
            }
        }
        repository.markExpired(tenant, approvalId);
        closeWorkflowWaiting(tenant, workflowRunId, approvalId, "expired");
        return false;
    }

    private void closeWorkflowWaiting(TenantContext tenant, UUID workflowRunId, UUID approvalId,
                                      String reason) {
        workflowRunRepository.transition(tenant, workflowRunId, "waiting_approval", "running", null,
                null, "workflow.approval.closed",
                Map.of("approvalId", approvalId.toString(), "reason", reason));
    }

    /** 同步等待审批结论；超时自动置 expired 并按拒绝继续。 */
    public boolean await(TenantContext tenant, UUID approvalId, int timeoutSeconds) {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            ApprovalRepository.ApprovalRow row = repository.find(tenant, approvalId).orElse(null);
            if (row == null) {
                return false;
            }
            if ("approved".equals(row.status())) {
                return true;
            }
            if (!"pending".equals(row.status())) {
                return false;
            }
            if (row.expiresAt().isBefore(OffsetDateTime.now(ZoneOffset.UTC))) {
                repository.markExpired(tenant, approvalId);
                return false;
            }
            RunRepository.RunRow run = runRepository.findRun(tenant, row.runId()).orElse(null);
            if (run == null || "canceled".equals(run.status())) {
                return false;
            }
            try {
                Thread.sleep(1000L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        repository.markExpired(tenant, approvalId);
        return false;
    }

    public ApprovalView decide(TenantContext tenant, UUID approvalId, ApprovalDecisionRequest request) {
        if (!canApproveRole(tenant)) {
            throw ForgeException.forbidden("需要 tenant_admin、tenant_owner、tool_admin、operator 或 approver 角色");
        }
        ApprovalRepository.ApprovalRow row = repository.find(tenant, approvalId)
                .orElseThrow(() -> ForgeException.notFound("APPROVAL_NOT_FOUND", "审批不存在或不属于当前租户"));
        if (!"pending".equals(row.status())) {
            throw new ForgeException("APPROVAL_NOT_PENDING", HttpStatus.CONFLICT,
                    "审批已结束，当前状态：" + row.status());
        }
        if (row.requestedBy().equals(tenant.userId())) {
            throw ForgeException.forbidden("不能审批自己发起的工具调用");
        }
        List<String> allowedRoles = row.approverRoles() == null ? List.of()
                : Arrays.asList(row.approverRoles());
        if (!allowedRoles.isEmpty() && allowedRoles.stream().noneMatch(tenant::hasRole)) {
            throw ForgeException.forbidden("当前角色不在该审批的审批人范围内");
        }
        if (row.expiresAt().isBefore(OffsetDateTime.now(ZoneOffset.UTC))) {
            repository.markExpired(tenant, approvalId);
            throw new ForgeException("APPROVAL_EXPIRED", HttpStatus.CONFLICT, "审批已过期");
        }
        String decision = request.decision().toUpperCase(java.util.Locale.ROOT);
        ApprovalRepository.DecisionResult result = repository.decide(tenant, approvalId,
                tenant.userId(), decision, request.comment());
        switch (result.result()) {
            case "duplicate" -> throw new ForgeException("APPROVAL_ALREADY_DECIDED_BY_USER",
                    HttpStatus.CONFLICT, "你已对该审批做出过决策");
            case "not_pending" -> throw new ForgeException("APPROVAL_NOT_PENDING", HttpStatus.CONFLICT,
                    "审批已结束");
            case "expired" -> throw new ForgeException("APPROVAL_EXPIRED", HttpStatus.CONFLICT, "审批已过期");
            case "not_found" -> throw ForgeException.notFound("APPROVAL_NOT_FOUND", "审批不存在");
            default -> {
                // 继续处理 approved / rejected / pending（四眼未凑齐）。
            }
        }
        boolean workflowTarget = "workflow".equals(row.targetType());
        if ("approved".equals(result.status()) || "rejected".equals(result.status())) {
            if (workflowTarget) {
                workflowRunRepository.transition(tenant, row.runId(), "waiting_approval", "running",
                        null, null, "workflow.resumed",
                        Map.of("approvalId", approvalId.toString(), "decision", result.status()));
                workflowRunRepository.appendEvent(tenant, row.runId(), "workflow.approval.decided",
                        Map.of("approvalId", approvalId.toString(), "decision", result.status(),
                                "approverId", tenant.userId().toString(),
                                "approvedCount", result.approvedCount(),
                                "requiredApprovals", row.requiredApprovals()));
            } else {
                runRepository.transition(tenant, row.runId(), "waiting_approval", "running", null, null,
                        "run.resumed", Map.of("approvalId", approvalId.toString(),
                                "decision", result.status()));
                runRepository.appendRunEvent(tenant, row.runId(), "tool.call.approval_decided",
                        Map.of("approvalId", approvalId.toString(), "decision", result.status(),
                                "approverId", tenant.userId().toString(),
                                "approvedCount", result.approvedCount(),
                                "requiredApprovals", row.requiredApprovals()));
            }
        } else if (workflowTarget) {
            workflowRunRepository.appendEvent(tenant, row.runId(), "workflow.approval.incomplete",
                    Map.of("approvalId", approvalId.toString(), "approvedCount", result.approvedCount(),
                            "requiredApprovals", row.requiredApprovals()));
        } else {
            runRepository.appendRunEvent(tenant, row.runId(), "tool.call.approval_incomplete",
                    Map.of("approvalId", approvalId.toString(), "approvedCount", result.approvedCount(),
                            "requiredApprovals", row.requiredApprovals()));
        }
        auditClient.record(new AuditActor(tenant, null, tenant.traceId()), "approval.decision",
                "approval", approvalId.toString(), result.status(), null,
                Map.of("runId", row.runId().toString(), "toolRef", row.toolRef(),
                        "approverId", tenant.userId().toString(),
                        "approvedCount", result.approvedCount(),
                        "requiredApprovals", row.requiredApprovals(),
                        "comment", request.comment() == null ? "" : request.comment()));
        log.info("审批完成 approvalId={} decision={} approver={}", approvalId, result.status(),
                tenant.userId());
        return detail(tenant, approvalId);
    }

    public PageResponse<ApprovalView> list(TenantContext tenant, String status, int page, int pageSize) {
        int limit = Math.min(Math.max(pageSize, 1), MAX_PAGE);
        int safePage = Math.max(page, 1);
        List<ApprovalView> items = repository.list(tenant, status, limit, (safePage - 1) * limit)
                .stream().map(row -> toView(tenant, row)).toList();
        long total = repository.count(tenant, status);
        String next = safePage * limit < total ? String.valueOf(safePage + 1) : null;
        return new PageResponse<>(items, next, total);
    }

    public ApprovalView detail(TenantContext tenant, UUID approvalId) {
        ApprovalRepository.ApprovalRow row = repository.find(tenant, approvalId)
                .orElseThrow(() -> ForgeException.notFound("APPROVAL_NOT_FOUND", "审批不存在或不属于当前租户"));
        return toView(tenant, row);
    }

    private ApprovalView toView(TenantContext tenant, ApprovalRepository.ApprovalRow row) {
        List<ApprovalDecisionView> decisions = new ArrayList<>();
        for (ApprovalRepository.DecisionRow decision : repository.decisions(tenant, row.id())) {
            decisions.add(new ApprovalDecisionView(decision.id().toString(), row.id().toString(),
                    decision.approverId().toString(), null, decision.decision(), decision.comment(),
                    decision.createdAt()));
        }
        boolean canApprove = "pending".equals(row.status())
                && !row.requestedBy().equals(tenant.userId())
                && canApproveRole(tenant)
                && (row.approverRoles() == null || row.approverRoles().length == 0
                    || Arrays.stream(row.approverRoles()).anyMatch(tenant::hasRole))
                && row.expiresAt().isAfter(OffsetDateTime.now(ZoneOffset.UTC));
        return new ApprovalView(
                row.id().toString(), row.runId().toString(), row.toolRef(), row.serverKey(),
                row.toolName(), row.riskLevel(), row.status(), row.requiredApprovals(),
                row.approvedCount(), row.approverRoles() == null ? List.of() : Arrays.asList(row.approverRoles()),
                value(row.requestedBy()), value(row.decidedBy()), row.expiresAt(), row.decidedAt(),
                row.comment(), readMap(row.argsPreview()), decisions, canApprove, row.createdAt(),
                row.targetType());
    }

    private boolean canApproveRole(TenantContext tenant) {
        return tenant.hasRole("tenant_admin") || tenant.hasRole("tenant_owner")
                || tenant.hasRole("tool_admin") || tenant.hasRole("operator") || tenant.hasRole("approver");
    }

    private int intValue(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private String value(Object value) {
        return value == null ? null : value.toString();
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception ex) {
            throw ForgeException.internal("APPROVAL_SERIALIZE_FAILED", "审批内容序列化失败", ex);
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

package com.forge.runtime.workflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.common.PageResponse;
import com.forge.contracts.workflow.WorkflowDtos.ChannelEventRequest;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowCheckpointView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowDefinitionView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowEventView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowRunCreateRequest;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowRunDetailView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowRunView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowStepView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerMatchView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerRequest;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerResult;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTurnView;
import com.forge.runtime.approval.ApprovalRepository;
import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.audit.AuditClient;
import com.forge.runtime.run.RunRepository;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

/**
 * 工作流运行服务：触发幂等创建、查询、取消与断点续跑，以及渠道事件/定时任务触发入口。
 * 触发即入队返回；执行由 WorkflowEngine 在独立线程池真实执行，不伪造成功。
 */
@Service
public class WorkflowRunService {

    private static final Logger log = LoggerFactory.getLogger(WorkflowRunService.class);
    private static final int MAX_PAGE_SIZE = 100;

    private final WorkflowRunRepository repo;
    private final WorkflowCatalogClient catalogClient;
    private final WorkflowEngine engine;
    private final WorkflowProperties properties;
    private final AuditClient auditClient;
    private final ApprovalRepository approvalRepository;
    private final ThreadPoolTaskExecutor executor;
    private final ObjectMapper json;

    public WorkflowRunService(WorkflowRunRepository repo, WorkflowCatalogClient catalogClient,
                              WorkflowEngine engine, WorkflowProperties properties,
                              AuditClient auditClient, ApprovalRepository approvalRepository,
                              @Qualifier("workflowExecutor") ThreadPoolTaskExecutor executor,
                              ObjectMapper json) {
        this.repo = repo;
        this.catalogClient = catalogClient;
        this.engine = engine;
        this.properties = properties;
        this.auditClient = auditClient;
        this.approvalRepository = approvalRepository;
        this.executor = executor;
        this.json = json;
    }

    // ---------- 触发 ----------

    public WorkflowTriggerResult createManual(AuditActor actor, WorkflowRunCreateRequest request) {
        TenantContext tenant = actor.tenant();
        UUID userId = requireUser(tenant);
        UUID workflowId = parseUuid(request.workflowId(), "WORKFLOW_NOT_FOUND", "工作流不存在");
        WorkflowDefinitionView definition = catalogClient.fetchDefinition(tenant, workflowId);
        requireTrigger(definition, "manual", "manual");
        return createRun(tenant, definition, "manual", "manual", request.idempotencyKey(),
                request.input(), userId);
    }

    public WorkflowTriggerResult triggerInternal(TenantContext tenant, UUID workflowId,
                                                 WorkflowTriggerRequest request) {
        String type = request.triggerType() == null ? "" : request.triggerType().trim();
        if (!List.of("manual", "webhook", "schedule", "channel").contains(type)) {
            throw ForgeException.badRequest("WORKFLOW_TRIGGER_TYPE_INVALID", "不支持的触发类型：" + type);
        }
        WorkflowDefinitionView definition = catalogClient.fetchDefinition(tenant, workflowId);
        String key = request.triggerKey();
        if (key == null || key.isBlank()) {
            if (!"manual".equals(type)) {
                throw ForgeException.badRequest("WORKFLOW_TRIGGER_KEY_REQUIRED", "触发器 key 不能为空");
            }
            key = "manual";
        }
        requireTrigger(definition, type, key);
        UUID requestedBy = parseUuidOrNull(request.requestedBy());
        if (requestedBy == null) {
            requestedBy = tenant.userId();
        }
        return createRun(tenant, definition, type, key, request.idempotencyKey(), request.payload(),
                requestedBy);
    }

    public List<WorkflowTriggerResult> onChannelEvent(TenantContext tenant, ChannelEventRequest request) {
        List<WorkflowTriggerMatchView> matches = catalogClient.matchChannelTriggers(tenant,
                request.channel(), request.eventType());
        List<WorkflowTriggerResult> results = new ArrayList<>();
        for (WorkflowTriggerMatchView match : matches) {
            WorkflowDefinitionView definition = fromMatch(match);
            results.add(createRun(tenant, definition, "channel", match.triggerKey(), request.eventId(),
                    request.payload(), tenant.userId()));
        }
        return results;
    }

    public List<WorkflowTriggerResult> runDueSchedules(TenantContext tenant) {
        List<WorkflowTriggerMatchView> due = catalogClient.claimDueSchedules(tenant);
        List<WorkflowTriggerResult> results = new ArrayList<>();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        for (WorkflowTriggerMatchView match : due) {
            OffsetDateTime scheduledAt = match.scheduledAt() == null ? now : match.scheduledAt();
            String idempotencyKey = "schedule:" + match.triggerKey() + ":" + scheduledAt.toEpochSecond();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("scheduledAt", scheduledAt.toString());
            payload.put("triggerKey", match.triggerKey());
            WorkflowDefinitionView definition = fromMatch(match);
            results.add(createRun(tenant, definition, "schedule", match.triggerKey(), idempotencyKey,
                    payload, null));
        }
        return results;
    }

    private WorkflowTriggerResult createRun(TenantContext tenant, WorkflowDefinitionView definition,
                                            String triggerType, String triggerKey,
                                            String idempotencyKey, Map<String, Object> payload,
                                            UUID requestedBy) {
        String idem = idempotencyKey == null || idempotencyKey.isBlank() ? null
                : idempotencyKey.trim();
        UUID workflowId = UUID.fromString(definition.workflowId());
        String safeTriggerKey = triggerKey == null ? "" : triggerKey;
        UUID requested = requestedBy == null ? new UUID(0L, 0L) : requestedBy;
        UUID runId = Uuid7.generate();
        String inputJson = write(payload == null ? Map.of() : payload);
        String definitionJson = write(definition.spec());
        boolean inserted = repo.insertRun(tenant, runId, workflowId,
                UUID.fromString(definition.versionId()), definition.workflowKey(),
                definition.workflowName(), definition.version(), triggerType, safeTriggerKey, idem,
                inputJson, definitionJson, properties.maxAttempts(), requested);
        if (!inserted) {
            WorkflowRunRepository.RunRow existing = repo.findByIdempotency(tenant, workflowId,
                            safeTriggerKey, idem)
                    .orElseThrow(() -> new ForgeException("WORKFLOW_IDEMPOTENCY_CONFLICT",
                            HttpStatus.CONFLICT, "幂等键冲突，但未找到已存在的运行"));
            return new WorkflowTriggerResult(toView(existing), false);
        }
        submit(tenant, runId, requested);
        WorkflowRunRepository.RunRow row = repo.findRun(tenant, runId)
                .orElseThrow(() -> ForgeException.notFound("WORKFLOW_RUN_NOT_FOUND", "工作流运行不存在"));
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("workflowId", workflowId.toString());
        detail.put("workflowKey", definition.workflowKey());
        detail.put("workflowVersion", definition.version());
        detail.put("triggerType", triggerType);
        detail.put("triggerKey", safeTriggerKey);
        detail.put("idempotencyKey", idem == null ? "" : idem);
        auditClient.recordSystem(tenant, "workflow.run.trigger", "workflow_run", runId.toString(),
                "success", null, detail);
        return new WorkflowTriggerResult(toView(row), true);
    }

    private void submit(TenantContext tenant, UUID runId, UUID requestedBy) {
        try {
            executor.execute(() -> engine.execute(tenant.tenantId(), requestedBy, runId));
        } catch (TaskRejectedException ex) {
            log.warn("工作流执行队列已满 runId={}", runId);
            repo.finishRun(tenant, runId, "queued", "failed", "{}", "WORKFLOW_QUEUE_FULL",
                    "工作流执行队列已满", "workflow.run.failed", Map.of("code", "WORKFLOW_QUEUE_FULL"));
            throw new ForgeException("WORKFLOW_QUEUE_FULL", HttpStatus.TOO_MANY_REQUESTS,
                    "工作流执行队列已满，请稍后重试");
        }
    }

    // ---------- 查询 / 取消 / 续跑 ----------

    public PageResponse<WorkflowRunView> list(TenantContext tenant, String workflowIdValue,
                                              String status, int page, int pageSize) {
        requireUser(tenant);
        UUID workflowId = workflowIdValue == null || workflowIdValue.isBlank() ? null
                : parseUuid(workflowIdValue, "WORKFLOW_NOT_FOUND", "工作流不存在");
        int limit = Math.min(Math.max(pageSize, 1), MAX_PAGE_SIZE);
        int safePage = Math.max(page, 1);
        List<WorkflowRunView> items = repo.listRuns(tenant, workflowId, status, limit,
                        (safePage - 1) * limit)
                .stream().map(this::toView).toList();
        long total = repo.countRuns(tenant, workflowId, status);
        String next = (long) safePage * limit < total ? String.valueOf(safePage + 1) : null;
        return new PageResponse<>(items, next, total);
    }

    public WorkflowRunDetailView detail(TenantContext tenant, String runIdValue) {
        requireUser(tenant);
        UUID runId = parseUuid(runIdValue, "WORKFLOW_RUN_NOT_FOUND", "工作流运行不存在");
        WorkflowRunRepository.RunRow row = requireRun(tenant, runId);
        List<WorkflowTurnView> turns = repo.listTurns(tenant, runId).stream()
                .map(turn -> new WorkflowTurnView(turn.id().toString(), turn.seq(), turn.nodeId(),
                        turn.nodeType(), turn.status(), readMap(turn.input()), readMap(turn.output()),
                        turn.error(), turn.startedAt(), turn.endedAt()))
                .toList();
        List<WorkflowStepView> steps = repo.listSteps(tenant, runId).stream()
                .map(step -> new WorkflowStepView(step.id().toString(), step.turnSeq(), step.seq(),
                        step.stepKey(), step.nodeId(), step.type(), step.status(), step.attempt(),
                        readMap(step.input()), readMap(step.output()), step.error(), step.latencyMs(),
                        step.startedAt(), step.endedAt()))
                .toList();
        List<WorkflowEventView> events = repo.listEvents(tenant, runId).stream()
                .map(event -> new WorkflowEventView(event.id().toString(), event.seq(), event.type(),
                        readMap(event.payload()), event.createdAt()))
                .toList();
        List<WorkflowCheckpointView> checkpoints = repo.listCheckpoints(tenant, runId).stream()
                .map(cp -> new WorkflowCheckpointView(cp.seq(), cp.stateVersion(), cp.createdAt()))
                .toList();
        return new WorkflowRunDetailView(toView(row), turns, steps, events, checkpoints);
    }

    public WorkflowRunView cancel(AuditActor actor, String runIdValue) {
        TenantContext tenant = actor.tenant();
        requireUser(tenant);
        UUID runId = parseUuid(runIdValue, "WORKFLOW_RUN_NOT_FOUND", "工作流运行不存在");
        WorkflowRunRepository.RunRow row = requireRun(tenant, runId);
        if (WorkflowRunStateMachine.isTerminal(row.status())) {
            return toView(row);
        }
        if ("queued".equals(row.status())) {
            repo.finishRun(tenant, runId, "queued", "canceled", "{}", "WORKFLOW_CANCELED",
                    "运行已取消", "workflow.run.canceled", Map.of());
        } else if ("waiting_approval".equals(row.status())) {
            approvalRepository.expirePendingForRun(tenant, runId);
            boolean canceled = repo.finishRun(tenant, runId, "waiting_approval", "canceled", "{}",
                    "WORKFLOW_CANCELED", "运行已取消", "workflow.run.canceled", Map.of());
            if (!canceled) {
                repo.requestCancel(tenant, runId);
            }
        } else {
            repo.requestCancel(tenant, runId);
        }
        auditClient.record(actor, "workflow.run.cancel", "workflow_run", runId.toString(),
                Map.of("status", row.status()));
        return toView(requireRun(tenant, runId));
    }

    public WorkflowRunView resume(AuditActor actor, String runIdValue) {
        TenantContext tenant = actor.tenant();
        requireUser(tenant);
        UUID runId = parseUuid(runIdValue, "WORKFLOW_RUN_NOT_FOUND", "工作流运行不存在");
        WorkflowRunRepository.RunRow row = requireRun(tenant, runId);
        if (!WorkflowRunStateMachine.isTerminal(row.status())) {
            throw ForgeException.badRequest("WORKFLOW_RUN_NOT_RESUMABLE",
                    "只有失败、取消或过期的工作流运行可以续跑");
        }
        if (row.attempt() >= row.maxAttempts()) {
            throw ForgeException.badRequest("WORKFLOW_ATTEMPTS_EXHAUSTED",
                    "工作流运行重试次数已达上限（" + row.maxAttempts() + "）");
        }
        boolean requeued = repo.requeue(tenant, runId, row.maxAttempts());
        if (!requeued) {
            throw ForgeException.badRequest("WORKFLOW_RUN_NOT_RESUMABLE", "工作流运行状态已变化，无法续跑");
        }
        submit(tenant, runId, row.requestedBy());
        auditClient.record(actor, "workflow.run.resume", "workflow_run", runId.toString(),
                Map.of("attempt", row.attempt() + 1));
        return toView(requireRun(tenant, runId));
    }

    // ---------- 辅助 ----------

    private WorkflowDefinitionView fromMatch(WorkflowTriggerMatchView match) {
        return new WorkflowDefinitionView(match.workflowId(), match.workflowKey(), match.workflowName(),
                match.versionId(), match.version(), match.specDigest(), match.spec(), List.of());
    }

    private void requireTrigger(WorkflowDefinitionView definition, String type, String key) {
        List<WorkflowTriggerView> triggers = definition.triggers() == null ? List.of()
                : definition.triggers();
        boolean found = triggers.stream().anyMatch(trigger -> type.equals(trigger.type())
                && key.equals(trigger.key()));
        if (!found) {
            throw ForgeException.badRequest("WORKFLOW_TRIGGER_NOT_FOUND",
                    "已发布版本未配置匹配的触发器：" + type + "/" + key);
        }
    }

    private WorkflowRunRepository.RunRow requireRun(TenantContext tenant, UUID runId) {
        return repo.findRun(tenant, runId)
                .orElseThrow(() -> ForgeException.notFound("WORKFLOW_RUN_NOT_FOUND", "工作流运行不存在或不属于当前租户"));
    }

    private WorkflowRunView toView(WorkflowRunRepository.RunRow row) {
        return new WorkflowRunView(
                row.id().toString(), row.workflowId().toString(), row.workflowKey(),
                row.workflowName(), row.workflowVersionId().toString(), row.workflowVersion(),
                row.status(), row.triggerType(), row.triggerKey(), row.idempotencyKey(),
                readMap(row.input()), readMap(row.output()), row.errorCode(), row.errorMessage(),
                row.currentStepId(), row.attempt(), row.maxAttempts(), row.cancelRequested(),
                row.requestedBy() == null ? null : row.requestedBy().toString(),
                row.createdAt(), row.startedAt(), row.endedAt(), row.turnCount(), row.stepCount());
    }

    private UUID requireUser(TenantContext tenant) {
        if (tenant.userId() == null) {
            throw new ForgeException(ErrorCodes.UNAUTHORIZED, HttpStatus.UNAUTHORIZED, "缺少用户身份");
        }
        return tenant.userId();
    }

    private UUID parseUuid(String value, String code, String message) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException ex) {
            throw ForgeException.badRequest(code, message);
        }
    }

    private UUID parseUuidOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "工作流运行数据序列化失败", ex);
        }
    }

    private Map<String, Object> readMap(String value) {
        if (value == null || value.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return json.readValue(value, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }
}

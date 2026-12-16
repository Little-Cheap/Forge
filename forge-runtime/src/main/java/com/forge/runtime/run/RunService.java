package com.forge.runtime.run;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.agent.AgentDefinitionView;
import com.forge.contracts.common.PageResponse;
import com.forge.contracts.run.CreateRunRequest;
import com.forge.contracts.run.RunCheckpointView;
import com.forge.contracts.run.RunDetailView;
import com.forge.contracts.run.RunEventView;
import com.forge.contracts.run.RunStepView;
import com.forge.contracts.run.RunTurnView;
import com.forge.contracts.run.RunView;
import com.forge.contracts.team.TeamDefinitionView;
import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.audit.AuditClient;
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
 * Run 生命周期：创建、排队、取消、续跑、查询。写操作由控制器审计，
 * 后台完成/失败由运行时以 system actor 补写审计；不会伪造未执行的结果。
 */
@Service
public class RunService {

    private static final Logger log = LoggerFactory.getLogger(RunService.class);
    private static final int MAX_PAGE_SIZE = 100;

    private final RunRepository repository;
    private final AgentCatalogClient catalogClient;
    private final TeamOrchestrator orchestrator;
    private final RunLimitGuard limitGuard;
    private final RunProperties properties;
    private final AuditClient auditClient;
    private final ThreadPoolTaskExecutor executor;
    private final ObjectMapper json;

    public RunService(RunRepository repository, AgentCatalogClient catalogClient,
                      TeamOrchestrator orchestrator, RunLimitGuard limitGuard,
                      RunProperties properties, AuditClient auditClient,
                      @Qualifier("runExecutor") ThreadPoolTaskExecutor executor, ObjectMapper json) {
        this.repository = repository;
        this.catalogClient = catalogClient;
        this.orchestrator = orchestrator;
        this.limitGuard = limitGuard;
        this.properties = properties;
        this.auditClient = auditClient;
        this.executor = executor;
        this.json = json;
    }

    public RunView create(AuditActor actor, CreateRunRequest request) {
        TenantContext tenant = actor.tenant();
        UUID userId = requireUser(tenant);
        boolean hasTeam = request.teamId() != null && !request.teamId().isBlank();
        boolean hasAgent = request.agentId() != null && !request.agentId().isBlank();
        if (hasTeam == hasAgent) {
            throw ForgeException.badRequest("RUN_TARGET_INVALID", "agentId 与 teamId 必须且只能填写一个");
        }
        String goal = request.goal() == null ? "" : request.goal().strip();
        if (goal.isEmpty()) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "运行目标不能为空");
        }

        String mode;
        UUID agentId;
        UUID agentVersionId;
        UUID teamId = null;
        String definitionJson;
        String agentName;
        String teamName = null;
        if (hasTeam) {
            teamId = parseUuid(request.teamId(), "RUN_TARGET_INVALID", "团队 ID 不合法");
            TeamDefinitionView team = catalogClient.fetchTeam(tenant, teamId);
            if (team.members() == null || team.members().isEmpty()) {
                throw ForgeException.badRequest("RUN_TEAM_EMPTY", "团队没有可执行成员");
            }
            if (!"supervisor".equals(team.topology()) && !"pipeline".equals(team.topology())) {
                throw ForgeException.badRequest("RUN_TOPOLOGY_UNSUPPORTED",
                        "P4 只支持 supervisor/pipeline，当前拓扑：" + team.topology());
            }
            AgentDefinitionView coordinator = team.coordinator();
            if (coordinator == null) {
                coordinator = team.members().get(0).agent();
            }
            agentId = UUID.fromString(coordinator.id());
            agentVersionId = UUID.fromString(coordinator.versionId());
            agentName = coordinator.name();
            teamName = team.name();
            mode = team.topology();
            definitionJson = write(Map.of("team", team));
        } else {
            agentId = parseUuid(request.agentId(), "RUN_TARGET_INVALID", "Agent ID 不合法");
            AgentDefinitionView agent = catalogClient.fetchAgent(tenant, agentId);
            agentVersionId = UUID.fromString(agent.versionId());
            agentName = agent.name();
            mode = "solo";
            definitionJson = write(Map.of("agent", agent));
        }

        if (repository.countCreatedToday(tenant) >= properties.maxRunsPerDay()) {
            throw new ForgeException("RUN_DAILY_QUOTA_EXCEEDED", HttpStatus.TOO_MANY_REQUESTS,
                    "租户今日运行次数已达上限（" + properties.maxRunsPerDay() + "）");
        }
        limitGuard.acquire(tenant.tenantId());
        UUID runId = Uuid7.generate();
        UUID sessionId = Uuid7.generate();
        try {
            repository.insertSession(tenant, sessionId, userId, agentId, agentVersionId,
                    "运行：" + abbreviate(goal, 40));
            Map<String, Object> input = new LinkedHashMap<>();
            if (request.inputs() != null) {
                input.putAll(request.inputs());
            }
            // goal 是运行主键语义的一部分，不允许被 inputs 中的同名字段覆盖。
            input.put("goal", goal);
            if (request.toolCalls() != null && !request.toolCalls().isEmpty()) {
                if (request.toolCalls().size() > 10) {
                    throw ForgeException.badRequest("RUN_TOOL_CALLS_TOO_MANY",
                            "单次运行最多执行 10 个工具调用");
                }
                for (CreateRunRequest.ToolCallRequest call : request.toolCalls()) {
                    if (call.toolRef() == null || !call.toolRef().matches("^mcp\\.[a-z][a-z0-9-]*\\.[A-Za-z0-9_.-]{1,64}$")) {
                        throw ForgeException.badRequest("RUN_TOOL_REF_INVALID",
                                "工具引用需为 mcp.serverKey.toolName：" + call.toolRef());
                    }
                }
                input.put("toolCalls", request.toolCalls());
            }
            repository.insertRun(tenant, runId, sessionId, agentId, agentVersionId, teamId, mode,
                    write(input), definitionJson, properties.maxAttempts());
            submit(tenant, runId);
        } catch (TaskRejectedException ex) {
            repository.transition(tenant, runId, "queued", "expired", "RUN_QUEUE_FULL",
                    "运行队列已满，请稍后重试", "run.expired", Map.of("reason", "queue_full"));
            limitGuard.release(tenant.tenantId());
            throw new ForgeException("RUN_QUEUE_FULL", HttpStatus.TOO_MANY_REQUESTS,
                    "运行队列已满，请稍后重试");
        } catch (RuntimeException ex) {
            limitGuard.release(tenant.tenantId());
            throw ex;
        }

        auditClient.record(actor, "run.create", "run", runId.toString(),
                Map.of("mode", mode, "teamId", teamId == null ? "" : teamId.toString(),
                        "agentId", agentId.toString(), "goalLength", goal.length()));
        RunRepository.RunRow row = repository.findRun(tenant, runId)
                .orElseThrow(() -> ForgeException.notFound("RUN_NOT_FOUND", "运行不存在"));
        return toView(tenant, row);
    }

    public PageResponse<RunView> list(TenantContext tenant, String status, String teamId,
                                      int page, int pageSize) {
        requireUser(tenant);
        UUID teamFilter = teamId == null || teamId.isBlank() ? null
                : parseUuid(teamId, ErrorCodes.INVALID_ARGUMENT, "团队 ID 不合法");
        int limit = Math.min(Math.max(pageSize, 1), MAX_PAGE_SIZE);
        int safePage = Math.max(page, 1);
        List<RunView> items = repository.listRuns(tenant, status, teamFilter, limit,
                        (safePage - 1) * limit)
                .stream().map(row -> toView(tenant, row)).toList();
        long total = repository.countRuns(tenant, status, teamFilter);
        String next = safePage * limit < total ? String.valueOf(safePage + 1) : null;
        return new PageResponse<>(items, next, total);
    }

    public RunDetailView detail(TenantContext tenant, String runIdValue) {
        requireUser(tenant);
        UUID runId = parseUuid(runIdValue, "RUN_NOT_FOUND", "运行不存在");
        RunRepository.RunRow row = requireRun(tenant, runId);
        List<RunTurnView> turns = repository.listTurns(tenant, runId).stream()
                .map(turn -> new RunTurnView(turn.id().toString(), turn.seq(), turn.status(),
                        turn.agentId(), turn.agentName(), turn.input(), turn.output(), turn.error(),
                        turn.startedAt(), turn.endedAt()))
                .toList();
        List<RunStepView> steps = repository.listSteps(tenant, runId).stream()
                .map(step -> new RunStepView(step.id().toString(), step.turnSeq(), step.seq(),
                        step.stepKey(), step.type(), step.agentId(), step.agentName(), step.status(),
                        step.attempt(), step.input(), step.output(), step.error(), step.tokenIn(),
                        step.tokenOut(), step.latencyMs(), step.startedAt(), step.endedAt()))
                .toList();
        List<RunEventView> events = events(tenant, runId);
        List<RunCheckpointView> checkpoints = repository.listCheckpoints(tenant, runId).stream()
                .map(cp -> new RunCheckpointView(cp.seq(), cp.stateVersion(), cp.createdAt()))
                .toList();
        return new RunDetailView(toView(tenant, row), turns, steps, events, checkpoints);
    }

    public List<RunEventView> events(TenantContext tenant, String runIdValue) {
        requireUser(tenant);
        UUID runId = parseUuid(runIdValue, "RUN_NOT_FOUND", "运行不存在");
        requireRun(tenant, runId);
        return events(tenant, runId);
    }

    public RunView cancel(AuditActor actor, String runIdValue) {
        TenantContext tenant = actor.tenant();
        requireUser(tenant);
        UUID runId = parseUuid(runIdValue, "RUN_NOT_FOUND", "运行不存在");
        RunRepository.RunRow row = requireRun(tenant, runId);
        if (RunStateMachine.isTerminal(row.status())) {
            return toView(tenant, row);
        }
        if ("queued".equals(row.status())) {
            repository.transition(tenant, runId, "queued", "canceled", "RUN_CANCELED",
                    "运行已取消", "run.canceled", Map.of("requestedBy", actor.tenant().userId()));
        } else {
            repository.requestCancel(tenant, runId);
        }
        auditClient.record(actor, "run.cancel", "run", runId.toString(),
                Map.of("status", row.status()));
        return toView(tenant, requireRun(tenant, runId));
    }

    public RunView resume(AuditActor actor, String runIdValue) {
        TenantContext tenant = actor.tenant();
        requireUser(tenant);
        UUID runId = parseUuid(runIdValue, "RUN_NOT_FOUND", "运行不存在");
        RunRepository.RunRow row = requireRun(tenant, runId);
        if (!RunStateMachine.isTerminal(row.status())) {
            throw ForgeException.badRequest("RUN_NOT_RESUMABLE", "只有失败、取消或过期的运行可以续跑");
        }
        if (row.attempt() >= row.maxAttempts()) {
            throw ForgeException.badRequest("RUN_ATTEMPTS_EXHAUSTED",
                    "运行重试次数已达上限（" + row.maxAttempts() + "）");
        }
        limitGuard.acquire(tenant.tenantId());
        try {
            boolean requeued = repository.requeue(tenant, runId, row.maxAttempts());
            if (!requeued) {
                throw ForgeException.badRequest("RUN_NOT_RESUMABLE", "运行状态已变化，无法续跑");
            }
            submit(tenant, runId);
        } catch (TaskRejectedException ex) {
            limitGuard.release(tenant.tenantId());
            throw new ForgeException("RUN_QUEUE_FULL", HttpStatus.TOO_MANY_REQUESTS,
                    "运行队列已满，请稍后重试");
        } catch (RuntimeException ex) {
            limitGuard.release(tenant.tenantId());
            throw ex;
        }
        auditClient.record(actor, "run.resume", "run", runId.toString(),
                Map.of("attempt", row.attempt() + 1));
        return toView(tenant, requireRun(tenant, runId));
    }

    private void submit(TenantContext tenant, UUID runId) {
        executor.execute(() -> executeBackground(tenant, runId));
    }

    private void executeBackground(TenantContext tenant, UUID runId) {
        TeamOrchestrator.Outcome outcome = null;
        try {
            RunRepository.RunRow row = repository.findRun(tenant, runId).orElse(null);
            if (row == null) {
                return;
            }
            outcome = orchestrator.execute(tenant, row);
            if (!"skipped".equals(outcome.status())) {
                auditClient.recordSystem(tenant, "run." + outcome.status(), "run", runId.toString(),
                        outcome.status(), outcome.errorCode(),
                        Map.of("mock", outcome.mock(), "tokens", outcome.tokenIn() + outcome.tokenOut()));
            }
        } catch (RuntimeException ex) {
            log.error("Run 后台执行异常 runId={}", runId, ex);
            markFailed(tenant, runId, ex);
        } finally {
            limitGuard.release(tenant.tenantId());
        }
    }

    private void markFailed(TenantContext tenant, UUID runId, RuntimeException ex) {
        RunRepository.RunRow row = repository.findRun(tenant, runId).orElse(null);
        if (row == null || RunStateMachine.isTerminal(row.status())) {
            return;
        }
        String code = ex instanceof ForgeException forge ? forge.getCode() : ErrorCodes.INTERNAL_ERROR;
        String message = ex.getMessage() == null ? "运行执行异常" : ex.getMessage();
        if ("running".equals(row.status())) {
            repository.finishRun(tenant, runId, "failed", "{\"text\":\"\"}", code, message,
                    Map.of("status", "failed", "code", code));
        } else if ("queued".equals(row.status())) {
            repository.transition(tenant, runId, "queued", "expired", code, message, "run.expired",
                    Map.of("code", code));
        }
        auditClient.recordSystem(tenant, "run.failed", "run", runId.toString(), "failed", code,
                Map.of("error", message));
    }

    private List<RunEventView> events(TenantContext tenant, UUID runId) {
        return repository.listEvents(tenant, runId).stream()
                .map(event -> new RunEventView(event.id().toString(), event.seq(), event.type(),
                        readMap(event.payload()), event.createdAt()))
                .toList();
    }

    private RunRepository.RunRow requireRun(TenantContext tenant, UUID runId) {
        return repository.findRun(tenant, runId)
                .orElseThrow(() -> ForgeException.notFound("RUN_NOT_FOUND", "运行不存在"));
    }

    private RunView toView(TenantContext tenant, RunRepository.RunRow row) {
        Map<String, Object> definition = readMap(row.definition());
        Map<String, Object> agent = map(definition.get("agent"));
        Map<String, Object> team = map(definition.get("team"));
        Map<String, Object> coordinator = map(team.get("coordinator"));
        Map<String, Object> input = readMap(row.input());
        Map<String, Object> output = readMap(row.output());
        String agentName = agent.get("name") == null ? string(coordinator.get("name")) : string(agent.get("name"));
        String teamName = string(team.get("name"));
        String agentId = row.agentId() != null ? row.agentId()
                : agent.get("id") == null ? string(coordinator.get("id")) : string(agent.get("id"));
        return new RunView(
                row.id().toString(),
                row.sessionId().toString(),
                row.teamId(),
                teamName,
                agentId,
                agentName,
                row.agentVersionId().toString(),
                row.mode(),
                teamName == null ? "solo" : row.mode(),
                row.status(),
                string(input.get("goal")),
                string(output.get("text")),
                row.mock(),
                row.errorCode(),
                row.errorMessage(),
                row.attempt(),
                row.tokenIn(),
                row.tokenOut(),
                row.totalTokens(),
                repository.countTurns(tenant, row.id()),
                repository.countSteps(tenant, row.id()),
                row.createdAt(),
                row.startedAt(),
                row.endedAt());
    }

    private Map<String, Object> readMap(String value) {
        if (value == null || value.isBlank()) {
            return Map.of();
        }
        try {
            return json.readValue(value, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception ex) {
            log.warn("运行 JSON 解析失败，返回空对象", ex);
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> raw ? (Map<String, Object>) raw : Map.of();
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "运行数据序列化失败", ex);
        }
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String abbreviate(String value, int max) {
        String compact = value.replaceAll("\\s+", " ").strip();
        return compact.length() <= max ? compact : compact.substring(0, max);
    }

    private static UUID requireUser(TenantContext tenant) {
        if (tenant.userId() == null) {
            throw new ForgeException(ErrorCodes.UNAUTHORIZED, HttpStatus.UNAUTHORIZED, "缺少用户身份");
        }
        return tenant.userId();
    }

    private static UUID parseUuid(String value, String code, String message) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException ex) {
            throw ForgeException.badRequest(code, message);
        }
    }
}

package com.forge.runtime.run;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.mcp.SensitiveDataMasker;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.agent.AgentDefinitionView;
import com.forge.contracts.team.TeamDefinitionView;
import com.forge.contracts.team.TeamMemberDefinitionView;
import com.forge.runtime.db.TenantJdbc;
import com.forge.runtime.knowledge.DocumentService;
import com.forge.runtime.knowledge.RetrievalHit;
import com.forge.runtime.knowledge.RetrievalResponse;
import com.forge.runtime.knowledge.RetrieveRequest;
import com.forge.runtime.tool.McpToolExecutor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 最小多智能体编排：supervisor（拆解 → 成员执行 → 汇总）与 pipeline（固定阶段串行）。
 *
 * <p>编排控制流由团队拓扑决定，不由模型自由决定；模型只负责各步骤的文本产出。
 * 每一步都先落 step/事件/检查点，失败按配置重试，续跑跳过已完成 step。
 * Mock 模型调用会在 run.mock 与 step 输出中显式标注，不伪装成真实模型结果。
 */
@Component
public class TeamOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(TeamOrchestrator.class);

    private final RunRepository repository;
    private final AgentModelClient modelClient;
    private final DocumentService documentService;
    private final TenantJdbc tenantJdbc;
    private final RunProperties properties;
    private final McpToolExecutor toolExecutor;
    private final ObjectMapper json;

    public TeamOrchestrator(RunRepository repository, AgentModelClient modelClient,
                            DocumentService documentService, TenantJdbc tenantJdbc,
                            RunProperties properties, McpToolExecutor toolExecutor, ObjectMapper json) {
        this.repository = repository;
        this.modelClient = modelClient;
        this.documentService = documentService;
        this.tenantJdbc = tenantJdbc;
        this.properties = properties;
        this.toolExecutor = toolExecutor;
        this.json = json;
    }

    public Outcome execute(TenantContext tenant, RunRepository.RunRow run) {
        if (!repository.startRun(tenant, run.id())) {
            return new Outcome("skipped", "{}", null, "RUN_NOT_QUEUED",
                    "Run 已被取消或不在排队状态", false, 0, 0);
        }
        Plan plan;
        Ctx ctx;
        try {
            plan = loadPlan(run);
            ctx = loadContext(tenant, run, plan);
        } catch (RuntimeException ex) {
            ForgeException failure = toForge(ex);
            Map<String, Object> output = Map.of("text", "", "error", failure.getMessage());
            repository.finishRun(tenant, run.id(), "failed", write(output), failure.getCode(),
                    failure.getMessage(), Map.of("status", "failed", "reason", failure.getMessage()));
            return new Outcome("failed", write(output), null, failure.getCode(),
                    failure.getMessage(), false, 0, 0);
        }

        try {
            repository.appendRunEvent(tenant, run.id(), "run.plan.loaded",
                    Map.of("mode", plan.mode(), "topology", plan.topology(),
                            "members", plan.members().size()));
            String text;
            if ("supervisor".equals(plan.topology())) {
                text = runSupervisor(tenant, ctx, plan);
            } else if ("pipeline".equals(plan.topology())) {
                text = runPipeline(tenant, ctx, plan);
            } else {
                text = runSolo(tenant, ctx, plan);
            }
            ctx.lastOutput = text;
            Map<String, Object> output = finalOutput(ctx, plan);
            repository.finishRun(tenant, run.id(), "succeeded", write(output), null, null,
                    Map.of("status", "succeeded", "mock", ctx.mock,
                            "tokens", ctx.tokenIn + ctx.tokenOut,
                            "steps", ctx.completed.size()));
            return new Outcome("succeeded", write(output), text, null, null, ctx.mock,
                    ctx.tokenIn, ctx.tokenOut);
        } catch (CanceledSignal signal) {
            Map<String, Object> output = finalOutput(ctx, plan);
            repository.finishRun(tenant, run.id(), "canceled", write(output), "RUN_CANCELED",
                    "运行已取消", Map.of("status", "canceled"));
            return new Outcome("canceled", write(output), ctx.lastOutput, "RUN_CANCELED",
                    "运行已取消", ctx.mock, ctx.tokenIn, ctx.tokenOut);
        } catch (RuntimeException ex) {
            ForgeException failure = toForge(ex);
            log.warn("Run 执行失败 runId={} code={} msg={}", run.id(), failure.getCode(),
                    failure.getMessage());
            Map<String, Object> output = finalOutput(ctx, plan);
            repository.finishRun(tenant, run.id(), "failed", write(output), failure.getCode(),
                    failure.getMessage(), Map.of("status", "failed", "code", failure.getCode(),
                            "reason", failure.getMessage()));
            return new Outcome("failed", write(output), ctx.lastOutput, failure.getCode(),
                    failure.getMessage(), ctx.mock, ctx.tokenIn, ctx.tokenOut);
        }
    }

    // ---------------------------------------------------------------- 拓扑

    private String runSolo(TenantContext tenant, Ctx ctx, Plan plan) {
        AgentDefinitionView agent = plan.coordinator();
        Turn turn = beginTurn(tenant, ctx, agent, "目标：" + ctx.goal);
        try {
            String knowledge = knowledgeStep(tenant, ctx, turn, "agent:knowledge", agent, ctx.goal);
            String toolResults = toolStep(tenant, ctx, turn, agent);
            StepOutcome result = modelStep(tenant, ctx, turn, "agent:model", agent,
                    soloPrompt(ctx.goal, knowledge, toolResults), "输出最终答案");
            finishTurn(tenant, ctx.runId, turn, "succeeded", result.text(), null);
            return result.text();
        } catch (CanceledSignal signal) {
            finishTurn(tenant, ctx.runId, turn, "canceled", null, "运行已取消");
            throw signal;
        } catch (RuntimeException ex) {
            finishTurn(tenant, ctx.runId, turn, "failed", null, ex.getMessage());
            throw ex;
        }
    }

    private String runSupervisor(TenantContext tenant, Ctx ctx, Plan plan) {
        AgentDefinitionView coordinator = plan.coordinator();
        String planText = planStep(tenant, ctx, coordinator, plan.members());
        ctx.planText = planText;
        ctx.memberResults.clear();
        ctx.memberOutputs.clear();
        ctx.checkpoint(repository, tenant);

        for (int index = 0; index < plan.members().size(); index += 1) {
            TeamMemberDefinitionView member = plan.members().get(index);
            AgentDefinitionView agent = member.agent();
            String keyPrefix = "member" + index;
            Turn turn = beginTurn(tenant, ctx, agent, "子任务：" + member.role());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("agentId", agent.id());
            result.put("agentName", agent.name());
            result.put("role", member.role());
            try {
                delegationStep(tenant, ctx, turn, keyPrefix + ":delegation", agent, member.role(), ctx.goal);
                String knowledge = knowledgeStep(tenant, ctx, turn, keyPrefix + ":knowledge", agent, ctx.goal);
                StepOutcome output = modelStep(tenant, ctx, turn, keyPrefix + ":model", agent,
                        memberPrompt(ctx.goal, member.role(), planText, ctx.memberOutputs, knowledge),
                        "完成子任务");
                ctx.memberOutputs.put(agent.id(), output.text());
                result.put("status", "succeeded");
                result.put("output", output.text());
                ctx.memberResults.add(result);
                finishTurn(tenant, ctx.runId, turn, "succeeded", output.text(), null);
                ctx.checkpoint(repository, tenant);
            } catch (CanceledSignal signal) {
                finishTurn(tenant, ctx.runId, turn, "canceled", null, "运行已取消");
                throw signal;
            } catch (RuntimeException ex) {
                result.put("status", "failed");
                result.put("error", ex.getMessage());
                ctx.memberResults.add(result);
                finishTurn(tenant, ctx.runId, turn, "failed", null, ex.getMessage());
                repository.appendRunEvent(tenant, ctx.runId, "subagent.failed",
                        Map.of("agentId", agent.id(), "role", member.role(),
                                "error", String.valueOf(ex.getMessage())));
                // 成员失败只终止该成员，协调者继续汇总其余结果并显式列出失败项。
            }
        }

        long succeeded = ctx.memberResults.stream()
                .filter(item -> "succeeded".equals(item.get("status"))).count();
        if (succeeded == 0) {
            throw new ForgeException("RUN_ALL_MEMBERS_FAILED", HttpStatus.BAD_GATEWAY,
                    "所有成员均执行失败，无法汇总结果");
        }
        String synthesis = synthesisStep(tenant, ctx, coordinator, plan);
        ctx.lastOutput = synthesis;
        ctx.checkpoint(repository, tenant);
        return synthesis;
    }

    private String runPipeline(TenantContext tenant, Ctx ctx, Plan plan) {
        String current = "";
        ctx.memberOutputs.clear();
        for (int index = 0; index < plan.members().size(); index += 1) {
            TeamMemberDefinitionView member = plan.members().get(index);
            AgentDefinitionView agent = member.agent();
            String keyPrefix = "stage" + index;
            Turn turn = beginTurn(tenant, ctx, agent, "阶段：" + member.role());
            try {
                String knowledge = knowledgeStep(tenant, ctx, turn, keyPrefix + ":knowledge", agent,
                        ctx.goal + (current.isBlank() ? "" : "\n上一阶段输出：" + current));
                StepOutcome output = modelStep(tenant, ctx, turn, keyPrefix + ":model", agent,
                        pipelinePrompt(ctx.goal, member.role(), current, knowledge),
                        "完成本阶段");
                current = output.text();
                finishTurn(tenant, ctx.runId, turn, "succeeded", current, null);
                ctx.lastOutput = current;
                ctx.memberOutputs.put(agent.id(), current);
                ctx.checkpoint(repository, tenant);
            } catch (CanceledSignal signal) {
                finishTurn(tenant, ctx.runId, turn, "canceled", null, "运行已取消");
                throw signal;
            } catch (RuntimeException ex) {
                finishTurn(tenant, ctx.runId, turn, "failed", null, ex.getMessage());
                throw ex;
            }
        }
        String strategy = String.valueOf(plan.synthesis().getOrDefault("strategy", "last-stage"));
        if ("concat".equals(strategy)) {
            List<String> pieces = new ArrayList<>();
            for (TeamMemberDefinitionView member : plan.members()) {
                String value = ctx.memberOutputs.get(member.agent().id());
                if (value != null && !value.isBlank()) {
                    pieces.add("【" + member.role() + "】\n" + value);
                }
            }
            return String.join("\n\n", pieces);
        }
        return current;
    }

    // ---------------------------------------------------------------- 步骤

    private String planStep(TenantContext tenant, Ctx ctx, AgentDefinitionView coordinator,
                            List<TeamMemberDefinitionView> members) {
        Turn turn = beginTurn(tenant, ctx, coordinator, "任务分解");
        try {
            String roles = members.stream().map(TeamMemberDefinitionView::role)
                    .reduce((left, right) -> left + "、" + right).orElse("");
            StepOutcome output = step(tenant, ctx, turn, "plan", "plan", coordinator,
                    Map.of("goal", ctx.goal, "roles", roles), () -> {
                        AgentModelClient.ModelResult result = modelClient.complete(tenant,
                                alias(coordinator), systemPrompt(coordinator, "协调者"),
                                "目标：" + ctx.goal + "\n可用成员角色：" + roles
                                        + "\n请把目标拆解为与成员角色对应的子任务，并说明汇总口径。",
                                temperature(coordinator), maxTokens(coordinator));
                        return StepOutcome.model(result);
                    });
            finishTurn(tenant, ctx.runId, turn, "succeeded", output.text(), null);
            return output.text();
        } catch (RuntimeException ex) {
            finishTurn(tenant, ctx.runId, turn, "failed", null, ex.getMessage());
            throw ex;
        }
    }

    private void delegationStep(TenantContext tenant, Ctx ctx, Turn turn, String stepKey,
                                AgentDefinitionView agent, String role, String goal) {
        step(tenant, ctx, turn, stepKey, "delegation", agent,
                Map.of("goal", goal, "role", role),
                () -> new StepOutcome(Map.of("role", role, "task", goal), null, 0, 0, false));
    }

    private String knowledgeStep(TenantContext tenant, Ctx ctx, Turn turn, String stepKey,
                                 AgentDefinitionView agent, String query) {
        List<String> kbRefs = stringList(map(agent.spec().get("knowledge")).get("kbRefs"));
        if (kbRefs.isEmpty()) {
            return "";
        }
        StepOutcome outcome = step(tenant, ctx, turn, stepKey, "knowledge", agent,
                Map.of("query", query, "kbRefs", kbRefs),
                () -> new StepOutcome(retrieve(tenant, kbRefs, query, agent), null, 0, 0, false));
        return renderKnowledge(outcome.output());
    }

    private StepOutcome modelStep(TenantContext tenant, Ctx ctx, Turn turn, String stepKey,
                                  AgentDefinitionView agent, String prompt, String label) {
        return step(tenant, ctx, turn, stepKey, "model", agent,
                Map.of("label", label, "alias", alias(agent), "prompt", prompt), () -> {
                    AgentModelClient.ModelResult result = modelClient.complete(tenant,
                            alias(agent), systemPrompt(agent, "团队成员"),
                            prompt, temperature(agent), maxTokens(agent));
                    return StepOutcome.model(result);
                });
    }

    private StepOutcome step(TenantContext tenant, Ctx ctx, Turn turn, String stepKey, String type,
                             AgentDefinitionView agent, Map<String, Object> input,
                             Supplier<StepOutcome> action) {
        if (ctx.completed.containsKey(stepKey)) {
            StepOutcome cached = StepOutcome.fromMap(ctx.completed.get(stepKey));
            repository.markStepResumed(tenant, ctx.runId, stepKey, write(cached.output()));
            repository.appendRunEvent(tenant, ctx.runId, "step.resumed",
                    Map.of("stepKey", stepKey, "type", type, "agent", agent.name()));
            return cached;
        }
        ctx.guard(tenant, repository);
        RuntimeException last = null;
        int attempts = 0;
        for (int index = 0; index < properties.stepAttempts(); index += 1) {
            attempts += 1;
            long startedAt = System.currentTimeMillis();
            try {
                StepOutcome outcome = action.get();
                int latency = (int) (System.currentTimeMillis() - startedAt);
                repository.upsertStep(tenant, ctx.runId, turn.id(), turn.seq(), ctx.nextStep(),
                        stepKey, type, agent.id(), agent.name(), "succeeded", attempts,
                        write(input), write(outcome.output()), null, outcome.tokenIn(),
                        outcome.tokenOut(), latency);
                ctx.record(stepKey, outcome, agent.id());
                repository.updateProgress(tenant, ctx.runId, outcome.tokenIn(), outcome.tokenOut(),
                        outcome.mock());
                repository.appendRunEvent(tenant, ctx.runId, "step.completed",
                        Map.of("stepKey", stepKey, "type", type, "agent", agent.name(),
                                "attempt", attempts, "mock", outcome.mock(),
                                "latencyMs", latency));
                ctx.checkpoint(repository, tenant);
                return outcome;
            } catch (CanceledSignal signal) {
                throw signal;
            } catch (RuntimeException ex) {
                last = ex;
                log.warn("步骤失败 runId={} step={} attempt={}：{}", ctx.runId, stepKey, attempts,
                        ex.getMessage());
                if (attempts < properties.stepAttempts()) {
                    sleep(120L * attempts);
                }
            }
        }
        repository.upsertStep(tenant, ctx.runId, turn.id(), turn.seq(), ctx.nextStep(), stepKey,
                type, agent.id(), agent.name(), "failed", attempts, write(input), "{}",
                last == null ? "未知错误" : last.getMessage(), 0, 0, null);
        repository.appendRunEvent(tenant, ctx.runId, "step.failed",
                Map.of("stepKey", stepKey, "type", type, "agent", agent.name(),
                        "attempts", attempts, "error", last == null ? "" : String.valueOf(last.getMessage())));
        if (last != null) {
            throw last;
        }
        throw new ForgeException("RUN_STEP_FAILED", HttpStatus.BAD_GATEWAY, "步骤执行失败：" + stepKey);
    }

    private String synthesisStep(TenantContext tenant, Ctx ctx, AgentDefinitionView coordinator,
                                 Plan plan) {
        String strategy = String.valueOf(plan.synthesis().getOrDefault("strategy", "coordinator-summary"));
        if (!"coordinator-summary".equals(strategy)) {
            List<String> pieces = new ArrayList<>();
            for (Map<String, Object> result : ctx.memberResults) {
                if ("succeeded".equals(result.get("status"))) {
                    pieces.add("【" + result.get("role") + "】\n" + result.get("output"));
                }
            }
            return String.join("\n\n", pieces);
        }
        Turn turn = beginTurn(tenant, ctx, coordinator, "结果汇总");
        try {
            StringBuilder materials = new StringBuilder();
            for (Map<String, Object> result : ctx.memberResults) {
                materials.append("成员：").append(result.get("agentName"))
                        .append("（").append(result.get("role")).append("）\n")
                        .append("状态：").append(result.get("status")).append("\n");
                if ("succeeded".equals(result.get("status"))) {
                    materials.append("产出：").append(result.get("output")).append("\n\n");
                } else {
                    materials.append("失败原因：").append(result.get("error")).append("\n\n");
                }
            }
            String prompt = "目标：" + ctx.goal + "\n\n任务拆解：\n" + safe(ctx.planText)
                    + "\n\n成员结果：\n" + materials
                    + "\n请汇总为最终答复，必须显式列出未完成或失败的成员，不得编造其产出。";
            StepOutcome output = step(tenant, ctx, turn, "synthesis", "synthesis", coordinator,
                    Map.of("strategy", strategy, "members", ctx.memberResults.size(),
                            "prompt", prompt), () -> {
                        AgentModelClient.ModelResult result = modelClient.complete(tenant,
                                alias(coordinator), systemPrompt(coordinator, "协调者"),
                                prompt, temperature(coordinator), maxTokens(coordinator));
                        return StepOutcome.model(result);
                    });
            finishTurn(tenant, ctx.runId, turn, "succeeded", output.text(), null);
            return output.text();
        } catch (CanceledSignal signal) {
            finishTurn(tenant, ctx.runId, turn, "canceled", null, "运行已取消");
            throw signal;
        } catch (RuntimeException ex) {
            finishTurn(tenant, ctx.runId, turn, "failed", null, ex.getMessage());
            throw ex;
        }
    }

    // ---------------------------------------------------------------- 检索与提示

    private Map<String, Object> retrieve(TenantContext tenant, List<String> kbRefs, String query,
                                         AgentDefinitionView agent) {
        int topK = intValue(map(agent.spec().get("knowledge")).get("topK"), 6);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("kbRefs", kbRefs);
        try {
            List<UUID> kbIds = new ArrayList<>();
            for (String ref : kbRefs) {
                List<String> ids = tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id::text FROM kb.knowledge_base
                         WHERE tenant_id = ? AND key = ? AND status = 'active' AND deleted_at IS NULL
                        """, (rs, rowNum) -> rs.getString("id"), tenant.tenantId(), ref));
                ids.forEach(id -> kbIds.add(UUID.fromString(id)));
            }
            List<RetrievalHit> hits = new ArrayList<>();
            for (UUID kbId : kbIds) {
                RetrievalResponse response = documentService.retrieve(tenant,
                        new RetrieveRequest(query, topK, kbId.toString()));
                hits.addAll(response.hits());
            }
            List<RetrievalHit> merged = hits.stream()
                    .sorted(Comparator.comparingDouble(RetrievalHit::score).reversed())
                    .limit(topK)
                    .toList();
            List<Map<String, Object>> items = new ArrayList<>();
            for (RetrievalHit hit : merged) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("chunkId", hit.chunkId());
                item.put("documentId", hit.documentId());
                item.put("title", hit.documentTitle());
                item.put("kb", hit.kbName());
                item.put("score", hit.score());
                item.put("snippet", snippet(hit.content(), 500));
                items.add(item);
            }
            result.put("hits", items);
        } catch (RuntimeException ex) {
            // 检索不可用不伪造命中：记录缺口，继续无知识上下文的执行。
            result.put("hits", List.of());
            result.put("warning", "知识检索失败：" + ex.getMessage());
        }
        return result;
    }

    private String toolStep(TenantContext tenant, Ctx ctx, Turn turn, AgentDefinitionView agent) {
        if (ctx.toolCalls.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        int index = 0;
        for (Map<String, Object> call : ctx.toolCalls) {
            ctx.guard(tenant, repository);
            String toolRef = String.valueOf(call.getOrDefault("toolRef", ""));
            Map<String, Object> arguments = map(call.get("arguments"));
            if (toolRef.isBlank()) {
                continue;
            }
            String stepKey = "agent:tool:" + index;
            index += 1;
            long startedAt = System.currentTimeMillis();
            McpToolExecutor.ToolOutcome outcome = toolExecutor.execute(tenant, ctx.runRow, stepKey,
                    toolRef, arguments);
            int latency = (int) (System.currentTimeMillis() - startedAt);
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("ok", outcome.ok());
            output.put("status", outcome.status());
            output.put("toolRef", toolRef);
            output.put("text", outcome.textForModel());
            if (outcome.errorCode() != null) {
                output.put("errorCode", outcome.errorCode());
                output.put("error", outcome.message());
            }
            if (outcome.approvalId() != null) {
                output.put("approvalId", outcome.approvalId());
            }
            repository.upsertStep(tenant, ctx.runId, turn.id(), turn.seq(), ctx.nextStep(), stepKey,
                    "tool", agent.id(), agent.name(), outcome.ok() ? "succeeded" : "failed", 1,
                    write(Map.of("toolRef", toolRef, "arguments", SensitiveDataMasker.maskMap(arguments))),
                    write(output), outcome.errorCode(), 0, 0, latency);
            repository.appendRunEvent(tenant, ctx.runId, "step.completed",
                    Map.of("stepKey", stepKey, "type", "tool", "agent", agent.name(),
                            "status", outcome.status(), "latencyMs", latency));
            ctx.checkpoint(repository, tenant);
            if (outcome.ok() && outcome.textForModel() != null
                    && !outcome.textForModel().isBlank()) {
                builder.append("工具 ").append(toolRef).append(" 返回：\n")
                        .append(outcome.textForModel()).append("\n\n");
            } else {
                builder.append("工具 ").append(toolRef).append(" 失败：")
                        .append(outcome.errorCode()).append(" ")
                        .append(outcome.message() == null ? "" : outcome.message()).append("\n");
            }
        }
        return builder.toString();
    }

    private String renderKnowledge(Map<String, Object> output) {
        Object warning = output.get("warning");
        List<Map<String, Object>> hits = listOfMaps(output.get("hits"));
        if (hits.isEmpty()) {
            return warning == null ? "" : "（" + warning + "）";
        }
        StringBuilder builder = new StringBuilder("可引用的知识片段：\n");
        for (Map<String, Object> hit : hits) {
            builder.append("- ").append(hit.get("title")).append("：")
                    .append(hit.get("snippet")).append("\n");
        }
        return builder.toString();
    }

    private String systemPrompt(AgentDefinitionView agent, String role) {
        Object prompt = map(agent.spec().get("prompt")).get("system");
        List<String> tools = listOfMaps(agent.spec().get("tools")).stream()
                .map(tool -> String.valueOf(tool.get("ref"))).toList();
        return (prompt == null ? "" : String.valueOf(prompt))
                + "\n\n你的团队角色：" + role
                + (tools.isEmpty() ? "" : "\n可用工具（仅声明，实际调用由平台策略控制）：" + String.join("、", tools));
    }

    private String soloPrompt(String goal, String knowledge, String toolResults) {
        return "目标：" + goal + (knowledge.isBlank() ? "" : "\n" + knowledge)
                + (toolResults == null || toolResults.isBlank() ? "" : "\n" + toolResults)
                + "\n请给出可执行的最终答复。";
    }

    private String memberPrompt(String goal, String role, String planText,
                                Map<String, String> memberOutputs, String knowledge) {
        StringBuilder builder = new StringBuilder();
        builder.append("总体目标：").append(goal).append("\n");
        builder.append("你的子任务角色：").append(role).append("\n");
        if (planText != null && !planText.isBlank()) {
            builder.append("协调者拆解：\n").append(planText).append("\n");
        }
        if (!memberOutputs.isEmpty()) {
            builder.append("已完成的成员产出：\n");
            memberOutputs.forEach((id, text) -> builder.append("- ").append(id).append("：")
                    .append(snippet(text, 600)).append("\n"));
        }
        if (knowledge != null && !knowledge.isBlank()) {
            builder.append(knowledge).append("\n");
        }
        builder.append("请只完成你的子任务，说明结论与依据。");
        return builder.toString();
    }

    private String pipelinePrompt(String goal, String role, String previous, String knowledge) {
        return "总体目标：" + goal + "\n当前阶段：" + role
                + (previous == null || previous.isBlank() ? "" : "\n上一阶段输出：\n" + previous)
                + (knowledge == null || knowledge.isBlank() ? "" : "\n" + knowledge)
                + "\n请完成当前阶段，输出可交给下一阶段的结果。";
    }

    // ---------------------------------------------------------------- 上下文与状态

    private Plan loadPlan(RunRepository.RunRow run) {
        Map<String, Object> definition = readMap(run.definition());
        if ("solo".equals(run.mode())) {
            AgentDefinitionView agent = json.convertValue(definition.get("agent"), AgentDefinitionView.class);
            if (agent == null) {
                throw new ForgeException("RUN_DEFINITION_MISSING", HttpStatus.CONFLICT,
                        "运行缺少 Agent 定义快照");
            }
            Map<String, Object> agentLimits = map(agent.spec().get("limits"));
            Map<String, Object> limits = new LinkedHashMap<>();
            limits.put("maxWallClockSeconds", intValue(agentLimits.get("timeoutSeconds"), 300));
            limits.put("maxTokensPerRun", intValue(agentLimits.get("maxTokensPerRun"), 40000));
            return new Plan("solo", "solo", agent, List.of(), limits, Map.of());
        }
        TeamDefinitionView team = json.convertValue(definition.get("team"), TeamDefinitionView.class);
        if (team == null) {
            throw new ForgeException("RUN_DEFINITION_MISSING", HttpStatus.CONFLICT,
                    "运行缺少团队定义快照");
        }
        Map<String, Object> limits = map(team.spec().get("limits"));
        Map<String, Object> synthesis = map(team.spec().get("synthesis"));
        AgentDefinitionView coordinator = team.coordinator();
        if ("pipeline".equals(team.topology()) && coordinator == null && !team.members().isEmpty()) {
            coordinator = team.members().get(0).agent();
        }
        if (coordinator == null) {
            throw new ForgeException("RUN_COORDINATOR_MISSING", HttpStatus.CONFLICT,
                    "团队缺少协调者，无法运行");
        }
        return new Plan(team.topology(), team.topology(), coordinator, team.members(), limits, synthesis);
    }

    private Ctx loadContext(TenantContext tenant, RunRepository.RunRow run, Plan plan) {
        Ctx ctx = new Ctx(run.id(), run.tenantId(), run.input(), plan, run);
        repository.latestCheckpoint(tenant, run.id()).ifPresent(checkpoint ->
                ctx.restore(readMap(checkpoint.state())));
        // 没有检查点时也要从已有 Turn/Step 继续编号，避免续跑撞 (run_id, seq) 唯一约束。
        ctx.ensureSequences(repository.maxTurnSeq(tenant, run.id()),
                repository.maxStepSeq(tenant, run.id()));
        return ctx;
    }

    private Map<String, Object> finalOutput(Ctx ctx, Plan plan) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("text", ctx.lastOutput == null ? "" : ctx.lastOutput);
        output.put("mode", plan.mode());
        output.put("topology", plan.topology());
        output.put("mock", ctx.mock);
        output.put("memberResults", ctx.memberResults);
        output.put("failedMembers", ctx.memberResults.stream()
                .filter(item -> !"succeeded".equals(item.get("status")))
                .map(item -> item.get("agentName")).filter(Objects::nonNull).toList());
        output.put("completedSteps", ctx.completed.size());
        return output;
    }

    private Turn beginTurn(TenantContext tenant, Ctx ctx, AgentDefinitionView agent, String input) {
        int seq = ctx.nextTurn();
        UUID turnId = repository.insertTurn(tenant, ctx.runId, seq, agent.id(), agent.name(), input);
        repository.appendRunEvent(tenant, ctx.runId, "turn.started",
                Map.of("seq", seq, "agent", agent.name()));
        return new Turn(turnId, seq);
    }

    private void finishTurn(TenantContext tenant, UUID runId, Turn turn, String status, String output,
                            String error) {
        repository.finishTurn(tenant, turn.id(), status, output, error);
        repository.appendRunEvent(tenant, runId, "turn.completed",
                Map.of("seq", turn.seq(), "status", status));
    }

    private String alias(AgentDefinitionView agent) {
        Object value = map(agent.spec().get("model")).get("alias");
        return value == null || String.valueOf(value).isBlank() ? "forge-standard" : String.valueOf(value);
    }

    private double temperature(AgentDefinitionView agent) {
        Object value = map(agent.spec().get("model")).get("temperature");
        return value instanceof Number number ? number.doubleValue() : 0.2;
    }

    private int maxTokens(AgentDefinitionView agent) {
        return intValue(map(agent.spec().get("model")).get("maxOutputTokens"), 1024);
    }

    private ForgeException toForge(RuntimeException ex) {
        if (ex instanceof ForgeException forge) {
            return forge;
        }
        return new ForgeException(ErrorCodes.INTERNAL_ERROR, HttpStatus.INTERNAL_SERVER_ERROR,
                "运行执行异常：" + ex.getMessage(), List.of(), ex);
    }

    private Map<String, Object> readMap(String value) {
        if (value == null || value.isBlank()) {
            return Map.of();
        }
        try {
            return json.readValue(value, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "运行快照解析失败", ex);
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "运行数据序列化失败", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> raw ? (Map<String, Object>) raw : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOfMaps(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(Map.class::isInstance)
                    .map(item -> (Map<String, Object>) item).toList();
        }
        return List.of();
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(item -> item != null && !String.valueOf(item).isBlank())
                    .map(String::valueOf).toList();
        }
        return List.of();
    }

    private static int intValue(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static String snippet(String value, int max) {
        if (value == null) {
            return "";
        }
        String compact = value.replaceAll("\\s+", " ").strip();
        return compact.length() <= max ? compact : compact.substring(0, max) + "…";
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    public record Outcome(String status, String outputJson, String text, String errorCode,
                          String errorMessage, boolean mock, long tokenIn, long tokenOut) {
    }

    private record Plan(String mode, String topology, AgentDefinitionView coordinator,
                        List<TeamMemberDefinitionView> members, Map<String, Object> limits,
                        Map<String, Object> synthesis) {
    }

    private record Turn(UUID id, int seq) {
    }

    private record StepOutcome(Map<String, Object> output, String text, long tokenIn, long tokenOut,
                               boolean mock) {
        static StepOutcome model(AgentModelClient.ModelResult result) {
            return new StepOutcome(Map.of("text", result.text()), result.text(),
                    result.tokenIn(), result.tokenOut(), result.mock());
        }

        static StepOutcome fromMap(Object value) {
            Map<String, Object> map = map(value);
            return new StepOutcome(map(map.get("output")),
                    map.get("text") == null ? null : String.valueOf(map.get("text")),
                    longValue(map.get("tokenIn")), longValue(map.get("tokenOut")),
                    Boolean.TRUE.equals(map.get("mock")));
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("output", output);
            map.put("text", text);
            map.put("tokenIn", tokenIn);
            map.put("tokenOut", tokenOut);
            map.put("mock", mock);
            return map;
        }

        private static long longValue(Object value) {
            return value instanceof Number number ? number.longValue() : 0L;
        }
    }

    private static final class CanceledSignal extends RuntimeException {
        CanceledSignal() {
            super("运行已取消");
        }
    }

    private final class Ctx {
        private final UUID runId;
        private final UUID tenantId;
        private final String goal;
        private final RunRepository.RunRow runRow;
        private final Plan plan;
        private final List<Map<String, Object>> toolCalls;
        private final long startedAt = System.currentTimeMillis();
        private final Map<String, Object> completed = new LinkedHashMap<>();
        private final Map<String, String> memberOutputs = new LinkedHashMap<>();
        private final List<Map<String, Object>> memberResults = new ArrayList<>();
        private String planText;
        private String lastOutput;
        private int turnSeq;
        private int stepSeq;
        private long tokenIn;
        private long tokenOut;
        private boolean mock;

        Ctx(UUID runId, UUID tenantId, String inputJson, Plan plan, RunRepository.RunRow runRow) {
            this.runId = runId;
            this.tenantId = tenantId;
            this.runRow = runRow;
            this.plan = plan;
            Map<String, Object> input = readMap(inputJson);
            Object goalValue = input.get("goal");
            this.goal = goalValue == null ? "" : String.valueOf(goalValue);
            this.toolCalls = listOfMaps(input.get("toolCalls"));
        }

        int nextTurn() {
            turnSeq += 1;
            return turnSeq;
        }

        int nextStep() {
            stepSeq += 1;
            return stepSeq;
        }

        void ensureSequences(int existingTurnSeq, int existingStepSeq) {
            turnSeq = Math.max(turnSeq, existingTurnSeq);
            stepSeq = Math.max(stepSeq, existingStepSeq);
        }

        void record(String key, StepOutcome outcome, String agentId) {
            completed.put(key, outcome.toMap());
            tokenIn += outcome.tokenIn();
            tokenOut += outcome.tokenOut();
            mock = mock || outcome.mock();
            if (outcome.text() != null && !outcome.text().isBlank()) {
                lastOutput = outcome.text();
            }
            if (agentId != null && outcome.text() != null && !outcome.text().isBlank()
                    && key.endsWith(":model")) {
                memberOutputs.put(agentId, outcome.text());
            }
        }

        void guard(TenantContext tenant, RunRepository repository) {
            if (repository.isCancelRequested(tenant, runId)) {
                throw new CanceledSignal();
            }
            long elapsed = System.currentTimeMillis() - startedAt;
            int maxWallClockSeconds = intValue(plan.limits().get("maxWallClockSeconds"), 300);
            if (elapsed > maxWallClockSeconds * 1000L) {
                throw new ForgeException("RUN_TIMEOUT", HttpStatus.REQUEST_TIMEOUT,
                        "运行超过 " + maxWallClockSeconds + " 秒");
            }
            int maxSteps = Math.max(4, plan.members().size() * 3 + 4);
            if (stepSeq > maxSteps) {
                throw new ForgeException("RUN_STEP_LIMIT_EXCEEDED", HttpStatus.TOO_MANY_REQUESTS,
                        "运行步骤超过上限 " + maxSteps);
            }
            long maxTokens = intValue(plan.limits().get("maxTokensPerRun"), 60000);
            if (!plan.limits().isEmpty() && tokenIn + tokenOut > maxTokens) {
                throw new ForgeException("RUN_TOKEN_LIMIT_EXCEEDED", HttpStatus.TOO_MANY_REQUESTS,
                        "运行 token 超过上限 " + maxTokens);
            }
        }

        void checkpoint(RunRepository repository, TenantContext tenant) {
            Map<String, Object> state = new LinkedHashMap<>();
            state.put("completedSteps", completed);
            state.put("memberOutputs", memberOutputs);
            state.put("memberResults", memberResults);
            state.put("plan", planText);
            state.put("lastOutput", lastOutput);
            state.put("turnSeq", turnSeq);
            state.put("stepSeq", stepSeq);
            state.put("tokenIn", tokenIn);
            state.put("tokenOut", tokenOut);
            state.put("mock", mock);
            repository.saveCheckpoint(tenant, runId, write(state),
                    repository.stateVersion(tenant, runId));
        }

        @SuppressWarnings("unchecked")
        void restore(Map<String, Object> state) {
            if (state.isEmpty()) {
                return;
            }
            completed.clear();
            Map<String, Object> steps = map(state.get("completedSteps"));
            completed.putAll(steps);
            memberOutputs.clear();
            map(state.get("memberOutputs")).forEach((key, value) ->
                    memberOutputs.put(key, value == null ? null : String.valueOf(value)));
            memberResults.clear();
            memberResults.addAll(listOfMaps(state.get("memberResults")));
            planText = state.get("plan") == null ? null : String.valueOf(state.get("plan"));
            lastOutput = state.get("lastOutput") == null ? null : String.valueOf(state.get("lastOutput"));
            turnSeq = intValue(state.get("turnSeq"), 0);
            stepSeq = intValue(state.get("stepSeq"), 0);
            tokenIn = state.get("tokenIn") instanceof Number number ? number.longValue() : 0;
            tokenOut = state.get("tokenOut") instanceof Number number ? number.longValue() : 0;
            mock = Boolean.TRUE.equals(state.get("mock"));
        }
    }
}

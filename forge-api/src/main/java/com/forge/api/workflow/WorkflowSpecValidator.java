package com.forge.api.workflow;

import com.forge.contracts.workflow.WorkflowDtos.WorkflowIssue;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 工作流定义校验：步骤类型、字段范围、引用关系与无环校验，触发器配置与 Webhook 密钥约束。
 * 高风险工具的审批约束由运行时 MCP 策略强制执行，这里只给出提示，不替代运行时策略。
 */
@Component
public class WorkflowSpecValidator {

    public static final int MAX_STEPS = 50;
    public static final int MAX_TRIGGERS = 10;
    private static final Pattern ID_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{0,31}$");
    private static final Pattern KEY_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{0,31}$");
    private static final Pattern TOOL_REF = Pattern.compile("^mcp\\.[a-z][a-z0-9-]*\\.[A-Za-z0-9_.-]{1,64}$");
    private static final Set<String> STEP_TYPES = Set.of(
            "mcp_tool", "agent", "team", "approval", "condition", "wait");
    private static final Set<String> TRIGGER_TYPES = Set.of("manual", "webhook", "schedule", "channel");

    public record TriggerDef(String key, String type, Map<String, Object> config, String secret) {
    }

    public record Result(List<WorkflowIssue> errors, List<WorkflowIssue> warnings,
                         List<TriggerDef> triggers) {
        public boolean valid() {
            return errors.isEmpty();
        }
    }

    public Result validate(Map<String, Object> spec, Map<String, Boolean> existingSecrets) {
        List<WorkflowIssue> errors = new ArrayList<>();
        List<WorkflowIssue> warnings = new ArrayList<>();
        if (spec == null) {
            errors.add(new WorkflowIssue("spec", "spec 不能为空"));
            return new Result(errors, warnings, List.of());
        }
        if (spec.get("variables") != null && !(spec.get("variables") instanceof Map<?, ?>)) {
            errors.add(new WorkflowIssue("spec.variables", "variables 必须是对象"));
        }
        List<TriggerDef> triggers = validateTriggers(spec.get("triggers"), existingSecrets, errors);
        validateSteps(spec.get("steps"), errors, warnings);
        return new Result(errors, warnings, triggers);
    }

    private List<TriggerDef> validateTriggers(Object raw, Map<String, Boolean> existingSecrets,
                                              List<WorkflowIssue> errors) {
        List<TriggerDef> result = new ArrayList<>();
        if (raw == null) {
            result.add(new TriggerDef("manual", "manual", Map.of(), null));
            return result;
        }
        if (!(raw instanceof List<?> list)) {
            errors.add(new WorkflowIssue("spec.triggers", "triggers 必须是数组"));
            return result;
        }
        if (list.size() > MAX_TRIGGERS) {
            errors.add(new WorkflowIssue("spec.triggers", "触发器数量不能超过 " + MAX_TRIGGERS));
            return result;
        }
        Set<String> keys = new HashSet<>();
        for (int index = 0; index < list.size(); index += 1) {
            String path = "spec.triggers[" + index + "]";
            if (!(list.get(index) instanceof Map<?, ?> rawMap)) {
                errors.add(new WorkflowIssue(path, "触发器必须是对象"));
                continue;
            }
            Map<String, Object> map = castMap(rawMap);
            String key = string(map.get("key"));
            String type = string(map.get("type"));
            if (key == null || !KEY_PATTERN.matcher(key).matches()) {
                errors.add(new WorkflowIssue(path + ".key", "key 需以小写字母开头，仅含小写字母、数字、下划线或连字符"));
                continue;
            }
            if (!keys.add(key)) {
                errors.add(new WorkflowIssue(path + ".key", "触发器 key 重复：" + key));
                continue;
            }
            if (type == null || !TRIGGER_TYPES.contains(type)) {
                errors.add(new WorkflowIssue(path + ".type", "触发器类型仅支持 manual/webhook/schedule/channel"));
                continue;
            }
            switch (type) {
                case "manual" -> result.add(new TriggerDef(key, "manual", Map.of(), null));
                case "webhook" -> validateWebhook(path, key, map, existingSecrets, errors, result);
                case "schedule" -> validateSchedule(path, key, map, errors, result);
                case "channel" -> validateChannel(path, key, map, errors, result);
                default -> {
                    // 上面已拦截。
                }
            }
        }
        if (result.isEmpty() && errors.isEmpty()) {
            result.add(new TriggerDef("manual", "manual", Map.of(), null));
        }
        return result;
    }

    private void validateWebhook(String path, String key, Map<String, Object> map,
                                 Map<String, Boolean> existingSecrets, List<WorkflowIssue> errors,
                                 List<TriggerDef> result) {
        String secret = string(map.get("secret"));
        boolean hasExisting = existingSecrets != null && Boolean.TRUE.equals(existingSecrets.get(key));
        if ((secret == null || secret.isBlank()) && !hasExisting) {
            errors.add(new WorkflowIssue(path + ".secret", "webhook 触发器必须提供密钥（至少 16 位）"));
        } else if (secret != null && !secret.isBlank() && secret.length() < 16) {
            errors.add(new WorkflowIssue(path + ".secret", "webhook 密钥长度至少 16 位"));
        }
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("auth", "hmac");
        config.put("signatureHeader", "X-Forge-Signature");
        config.put("timestampHeader", "X-Forge-Timestamp");
        config.put("maxSkewSeconds", 300);
        result.add(new TriggerDef(key, "webhook", config, secret == null || secret.isBlank() ? null : secret));
    }

    private void validateSchedule(String path, String key, Map<String, Object> map,
                                  List<WorkflowIssue> errors, List<TriggerDef> result) {
        String frequency = string(map.get("frequency"));
        if (frequency == null || (!"daily".equals(frequency) && !"weekly".equals(frequency))) {
            errors.add(new WorkflowIssue(path + ".frequency", "frequency 仅支持 daily/weekly"));
            return;
        }
        Integer hour = intValue(map.get("hourOfDay"));
        if (hour == null || hour < 0 || hour > 23) {
            errors.add(new WorkflowIssue(path + ".hourOfDay", "hourOfDay 必须在 0-23 之间"));
            return;
        }
        Integer dayOfWeek = null;
        if ("weekly".equals(frequency)) {
            dayOfWeek = intValue(map.get("dayOfWeek"));
            if (dayOfWeek == null || dayOfWeek < 1 || dayOfWeek > 7) {
                errors.add(new WorkflowIssue(path + ".dayOfWeek", "weekly 触发器的 dayOfWeek 必须在 1-7 之间（1=周一）"));
                return;
            }
        }
        String timezone = string(map.get("timezone"));
        if (timezone == null || timezone.isBlank()) {
            timezone = "Asia/Shanghai";
        }
        try {
            ZoneId.of(timezone);
        } catch (RuntimeException ex) {
            errors.add(new WorkflowIssue(path + ".timezone", "时区不合法：" + timezone));
            return;
        }
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("frequency", frequency);
        config.put("hourOfDay", hour);
        if (dayOfWeek != null) {
            config.put("dayOfWeek", dayOfWeek);
        }
        config.put("timezone", timezone);
        result.add(new TriggerDef(key, "schedule", config, null));
    }

    private void validateChannel(String path, String key, Map<String, Object> map,
                                 List<WorkflowIssue> errors, List<TriggerDef> result) {
        String channel = string(map.get("channel"));
        if (channel == null || channel.isBlank()) {
            channel = "any";
        }
        if (!Set.of("any", "feishu", "wecom").contains(channel)) {
            errors.add(new WorkflowIssue(path + ".channel", "channel 仅支持 any/feishu/wecom"));
            return;
        }
        String eventType = string(map.get("eventType"));
        if (eventType == null || eventType.isBlank() || eventType.length() > 64) {
            errors.add(new WorkflowIssue(path + ".eventType", "eventType 必填，例如 ticket.created 或 message.received"));
            return;
        }
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("channel", channel);
        config.put("eventType", eventType);
        result.add(new TriggerDef(key, "channel", config, null));
    }

    private void validateSteps(Object raw, List<WorkflowIssue> errors, List<WorkflowIssue> warnings) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            errors.add(new WorkflowIssue("spec.steps", "steps 至少包含一个步骤"));
            return;
        }
        if (list.size() > MAX_STEPS) {
            errors.add(new WorkflowIssue("spec.steps", "步骤数量不能超过 " + MAX_STEPS));
            return;
        }
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (int index = 0; index < list.size(); index += 1) {
            String path = "spec.steps[" + index + "]";
            if (!(list.get(index) instanceof Map<?, ?> rawMap)) {
                errors.add(new WorkflowIssue(path, "步骤必须是对象"));
                continue;
            }
            Map<String, Object> step = castMap(rawMap);
            String id = string(step.get("id"));
            if (id == null || !ID_PATTERN.matcher(id).matches()) {
                errors.add(new WorkflowIssue(path + ".id", "步骤 id 需以小写字母开头，仅含小写字母、数字、下划线或连字符"));
                continue;
            }
            if (byId.containsKey(id)) {
                errors.add(new WorkflowIssue(path + ".id", "步骤 id 重复：" + id));
                continue;
            }
            byId.put(id, step);
        }
        for (Map.Entry<String, Map<String, Object>> entry : byId.entrySet()) {
            validateStep(entry.getKey(), entry.getValue(), byId.keySet(), errors, warnings);
        }
        detectCycles(list, byId, errors);
    }

    private void validateStep(String id, Map<String, Object> step, Set<String> ids,
                              List<WorkflowIssue> errors, List<WorkflowIssue> warnings) {
        String path = "spec.steps[" + id + "]";
        String type = string(step.get("type"));
        if (type == null || !STEP_TYPES.contains(type)) {
            errors.add(new WorkflowIssue(path + ".type", "步骤类型仅支持 mcp_tool/agent/team/approval/condition/wait"));
            return;
        }
        if (step.get("next") != null) {
            String next = string(step.get("next"));
            if (next == null || !ids.contains(next)) {
                errors.add(new WorkflowIssue(path + ".next", "next 引用的步骤不存在：" + step.get("next")));
            }
        }
        switch (type) {
            case "mcp_tool" -> validateMcpTool(path, step, errors, warnings);
            case "agent", "team" -> validateAgentStep(path, step, errors);
            case "approval" -> validateApproval(path, step, errors);
            case "condition" -> validateCondition(path, step, ids, errors);
            case "wait" -> validateWait(path, step, errors);
            default -> {
                // 上面已拦截。
            }
        }
    }

    private void validateMcpTool(String path, Map<String, Object> step, List<WorkflowIssue> errors,
                                 List<WorkflowIssue> warnings) {
        String toolRef = string(step.get("toolRef"));
        if (toolRef == null || !TOOL_REF.matcher(toolRef).matches()) {
            errors.add(new WorkflowIssue(path + ".toolRef", "toolRef 需为 mcp.serverKey.toolName"));
        }
        if (step.get("arguments") != null && !(step.get("arguments") instanceof Map<?, ?>)) {
            errors.add(new WorkflowIssue(path + ".arguments", "arguments 必须是对象"));
        }
        checkIntRange(path + ".timeoutSeconds", step.get("timeoutSeconds"), 1, 120, errors);
        checkIntRange(path + ".retries", step.get("retries"), 0, 5, errors);
        checkOnError(path, step, errors);
        if (step.get("compensation") != null) {
            if (!(step.get("compensation") instanceof Map<?, ?> rawComp)) {
                errors.add(new WorkflowIssue(path + ".compensation", "compensation 必须是对象"));
            } else {
                Map<String, Object> comp = castMap(rawComp);
                String compRef = string(comp.get("toolRef"));
                if (compRef == null || !TOOL_REF.matcher(compRef).matches()) {
                    errors.add(new WorkflowIssue(path + ".compensation.toolRef",
                            "补偿步骤 toolRef 需为 mcp.serverKey.toolName"));
                }
                if (comp.get("arguments") != null && !(comp.get("arguments") instanceof Map<?, ?>)) {
                    errors.add(new WorkflowIssue(path + ".compensation.arguments", "补偿参数必须是对象"));
                }
            }
        }
        warnings.add(new WorkflowIssue(path + ".toolRef",
                "MCP 工具将复用运行时策略、凭据与审批；高风险写操作由运行时强制审批"));
    }

    private void validateAgentStep(String path, Map<String, Object> step, List<WorkflowIssue> errors) {
        String targetId = string(step.get("targetId"));
        try {
            UUID.fromString(targetId);
        } catch (RuntimeException ex) {
            errors.add(new WorkflowIssue(path + ".targetId", "targetId 必须是合法 UUID"));
        }
        String goal = string(step.get("goal"));
        if (goal == null || goal.isBlank() || goal.length() > 4000) {
            errors.add(new WorkflowIssue(path + ".goal", "goal 必填且不超过 4000 字"));
        }
        checkIntRange(path + ".timeoutSeconds", step.get("timeoutSeconds"), 5, 3600, errors);
        checkIntRange(path + ".retries", step.get("retries"), 0, 3, errors);
        checkOnError(path, step, errors);
    }

    private void validateApproval(String path, Map<String, Object> step, List<WorkflowIssue> errors) {
        String title = string(step.get("title"));
        if (title == null || title.isBlank() || title.length() > 200) {
            errors.add(new WorkflowIssue(path + ".title", "审批标题必填且不超过 200 字"));
        }
        String description = string(step.get("description"));
        if (description != null && description.length() > 1000) {
            errors.add(new WorkflowIssue(path + ".description", "审批说明不超过 1000 字"));
        }
        checkIntRange(path + ".requiredApprovals", step.get("requiredApprovals"), 1, 3, errors);
        checkIntRange(path + ".expiresInSeconds", step.get("expiresInSeconds"), 60, 86400, errors);
        if (step.get("approverRoles") != null) {
            if (!(step.get("approverRoles") instanceof List<?> roles)) {
                errors.add(new WorkflowIssue(path + ".approverRoles", "approverRoles 必须是字符串数组"));
            } else if (roles.stream().anyMatch(role -> !(role instanceof String) || ((String) role).isBlank())) {
                errors.add(new WorkflowIssue(path + ".approverRoles", "approverRoles 不能包含空值"));
            }
        }
        checkIntRange(path + ".retries", step.get("retries"), 0, 0, errors);
    }

    private void validateCondition(String path, Map<String, Object> step, Set<String> ids,
                                   List<WorkflowIssue> errors) {
        String expression = string(step.get("expression"));
        if (expression == null || expression.isBlank() || expression.length() > 1000) {
            errors.add(new WorkflowIssue(path + ".expression", "条件表达式必填且不超过 1000 字"));
        }
        String thenStep = string(step.get("then"));
        String elseStep = string(step.get("else"));
        if (thenStep == null || !ids.contains(thenStep)) {
            errors.add(new WorkflowIssue(path + ".then", "then 引用的步骤不存在：" + step.get("then")));
        }
        if (elseStep == null || !ids.contains(elseStep)) {
            errors.add(new WorkflowIssue(path + ".else", "else 引用的步骤不存在：" + step.get("else")));
        }
    }

    private void validateWait(String path, Map<String, Object> step, List<WorkflowIssue> errors) {
        checkIntRange(path + ".seconds", step.get("seconds"), 1, 300, errors);
        if (step.get("seconds") == null) {
            errors.add(new WorkflowIssue(path + ".seconds", "wait 步骤必须填写 seconds（1-300）"));
        }
        checkOnError(path, step, errors);
    }

    private void checkOnError(String path, Map<String, Object> step, List<WorkflowIssue> errors) {
        String onError = string(step.get("onError"));
        if (onError != null && !Set.of("fail", "continue").contains(onError)) {
            errors.add(new WorkflowIssue(path + ".onError", "onError 仅支持 fail/continue"));
        }
    }

    private void checkIntRange(String path, Object value, int min, int max, List<WorkflowIssue> errors) {
        if (value == null) {
            return;
        }
        Integer parsed = intValue(value);
        if (parsed == null || parsed < min || parsed > max) {
            errors.add(new WorkflowIssue(path, "取值必须在 " + min + "-" + max + " 之间"));
        }
    }

    private void detectCycles(List<?> rawSteps, Map<String, Map<String, Object>> byId,
                              List<WorkflowIssue> errors) {
        Map<String, List<String>> edges = new HashMap<>();
        for (int index = 0; index < rawSteps.size(); index += 1) {
            Map<String, Object> step = castMap(rawSteps.get(index));
            String id = string(step.get("id"));
            if (id == null || !byId.containsKey(id)) {
                continue;
            }
            List<String> targets = new ArrayList<>();
            String type = string(step.get("type"));
            if ("condition".equals(type)) {
                addIfPresent(targets, string(step.get("then")), byId);
                addIfPresent(targets, string(step.get("else")), byId);
            } else {
                String next = string(step.get("next"));
                if (next != null) {
                    addIfPresent(targets, next, byId);
                } else if (index + 1 < rawSteps.size()) {
                    Map<String, Object> following = castMap(rawSteps.get(index + 1));
                    addIfPresent(targets, string(following.get("id")), byId);
                }
            }
            edges.put(id, targets);
        }
        Map<String, Integer> state = new HashMap<>();
        for (String id : byId.keySet()) {
            if (hasCycle(id, edges, state)) {
                errors.add(new WorkflowIssue("spec.steps", "流程步骤存在环，无法确定执行顺序"));
                return;
            }
        }
    }

    private boolean hasCycle(String id, Map<String, List<String>> edges, Map<String, Integer> state) {
        int current = state.getOrDefault(id, 0);
        if (current == 1) {
            return true;
        }
        if (current == 2) {
            return false;
        }
        state.put(id, 1);
        for (String target : edges.getOrDefault(id, List.of())) {
            if (hasCycle(target, edges, state)) {
                return true;
            }
        }
        state.put(id, 2);
        return false;
    }

    private void addIfPresent(List<String> targets, String id, Map<String, Map<String, Object>> byId) {
        if (id != null && byId.containsKey(id)) {
            targets.add(id);
        }
    }

    public static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    public static Integer intValue(Object value) {
        if (value instanceof Number number) {
            double d = number.doubleValue();
            if (d == Math.rint(d)) {
                return number.intValue();
            }
            return null;
        }
        if (value instanceof String text && text.matches("-?\\d+")) {
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> castMap(Object value) {
        return value instanceof Map<?, ?> raw ? (Map<String, Object>) raw : new LinkedHashMap<>();
    }
}

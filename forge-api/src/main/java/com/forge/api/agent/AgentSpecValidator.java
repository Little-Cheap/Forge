package com.forge.api.agent;

import com.forge.common.error.ApiFieldError;
import com.forge.common.error.ForgeException;
import com.forge.contracts.agent.AgentTemplateView;
import com.forge.contracts.agent.AgentToolRef;
import com.forge.contracts.agent.CreateAgentRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Agent 定义校验与归一化。校验在发布前完成：模型别名、工具引用、知识库引用、
 * 权限与限额必须合法，运行时不接受未通过校验的定义。
 */
public final class AgentSpecValidator {

    private static final Pattern KEY_PATTERN = Pattern.compile("^[a-z][a-z0-9-]{2,31}$");
    private static final Pattern ALIAS_PATTERN = Pattern.compile("^[a-z][a-z0-9-]{1,63}$");
    private static final Pattern TOOL_PATTERN = Pattern.compile("^(builtin|mcp):[a-z][a-z0-9_.-]{1,63}$");
    private static final Pattern KB_PATTERN = Pattern.compile("^[a-z][a-z0-9-]{1,63}$");
    private static final Set<String> POLICIES = Set.of("allow", "approval", "deny");

    private AgentSpecValidator() {
    }

    /** 模板默认值 + 请求显式覆盖，生成可发布的不可变 spec。 */
    public static Map<String, Object> build(CreateAgentRequest request, AgentTemplateView template) {
        List<ApiFieldError> errors = new ArrayList<>();
        String modelAlias = firstNonBlank(request.modelAlias(),
                template == null ? null : template.modelAlias(), "forge-standard");
        String systemPrompt = firstNonBlank(request.systemPrompt(),
                template == null ? null : template.systemPrompt());
        if (systemPrompt == null) {
            errors.add(new ApiFieldError("systemPrompt", "未选择模板时必须填写系统提示"));
        }
        if (!ALIAS_PATTERN.matcher(modelAlias).matches()) {
            errors.add(new ApiFieldError("modelAlias", "模型别名需匹配 ^[a-z][a-z0-9-]{1,63}$"));
        }
        double temperature = request.temperature() == null ? 0.2 : request.temperature();
        if (temperature < 0 || temperature > 2) {
            errors.add(new ApiFieldError("temperature", "temperature 必须在 0 到 2 之间"));
        }
        int maxOutputTokens = request.maxOutputTokens() == null ? 1024 : request.maxOutputTokens();

        List<Map<String, Object>> tools = new ArrayList<>();
        Set<String> seenTools = new LinkedHashSet<>();
        if (request.tools() != null) {
            for (AgentToolRef tool : request.tools()) {
                if (tool == null || tool.ref() == null) {
                    continue;
                }
                String ref = tool.ref().trim();
                if (!TOOL_PATTERN.matcher(ref).matches()) {
                    errors.add(new ApiFieldError("tools", "工具引用不合法：" + ref));
                }
                if (!seenTools.add(ref)) {
                    continue;
                }
                String policy = tool.policy() == null || tool.policy().isBlank() ? "allow" : tool.policy();
                if (!POLICIES.contains(policy)) {
                    errors.add(new ApiFieldError("tools", "工具策略不合法：" + policy));
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("ref", ref);
                item.put("policy", policy);
                tools.add(item);
            }
        } else if (template != null) {
            for (String ref : template.tools()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("ref", ref);
                item.put("policy", "allow");
                tools.add(item);
            }
        }

        List<String> kbRefs = request.kbRefs() != null ? request.kbRefs()
                : template == null ? List.of() : template.kbRefs();
        List<String> normalizedKbRefs = new ArrayList<>();
        for (String ref : new LinkedHashSet<>(kbRefs)) {
            if (ref == null || ref.isBlank()) {
                continue;
            }
            if (!KB_PATTERN.matcher(ref.trim()).matches()) {
                errors.add(new ApiFieldError("kbRefs", "知识库引用不合法：" + ref));
            }
            normalizedKbRefs.add(ref.trim());
        }

        String visibility = request.visibility() == null ? "tenant" : request.visibility();
        List<String> roles = new ArrayList<>();
        if (request.roles() != null) {
            for (String role : request.roles()) {
                if (role != null && !role.isBlank()) {
                    roles.add(role.trim());
                }
            }
        }

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("alias", modelAlias);
        model.put("temperature", temperature);
        model.put("maxOutputTokens", maxOutputTokens);
        model.put("fallbackAlias", "forge-economy");

        Map<String, Object> prompt = new LinkedHashMap<>();
        prompt.put("system", systemPrompt == null ? "" : systemPrompt.strip());
        prompt.put("variables", List.of());

        Map<String, Object> knowledge = new LinkedHashMap<>();
        knowledge.put("kbRefs", normalizedKbRefs);
        knowledge.put("topK", 6);
        knowledge.put("citation", "optional");

        Map<String, Object> memory = new LinkedHashMap<>();
        memory.put("longTerm", false);
        memory.put("scope", "agent");
        memory.put("writePolicy", "off");

        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maxTurns", request.maxTurns() == null ? 4 : request.maxTurns());
        limits.put("maxSteps", request.maxSteps() == null ? 12 : request.maxSteps());
        limits.put("timeoutSeconds", request.timeoutSeconds() == null ? 180 : request.timeoutSeconds());
        limits.put("maxTokensPerRun", request.maxTokensPerRun() == null ? 40000 : request.maxTokensPerRun());

        Map<String, Object> permissions = new LinkedHashMap<>();
        permissions.put("visibility", visibility);
        permissions.put("roles", roles);

        Map<String, Object> guardrails = new LinkedHashMap<>();
        guardrails.put("piiMasking", true);
        guardrails.put("promptInjection", "warn");

        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("model", model);
        spec.put("prompt", prompt);
        spec.put("tools", tools);
        spec.put("knowledge", knowledge);
        spec.put("memory", memory);
        spec.put("sandbox", Map.of("enabled", false));
        spec.put("limits", limits);
        spec.put("permissions", permissions);
        spec.put("guardrails", guardrails);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("key", request.key());
        metadata.put("name", request.name());
        metadata.put("description", request.description());
        metadata.put("templateKey", request.templateKey());

        Map<String, Object> document = new LinkedHashMap<>();
        document.put("apiVersion", "forge/v1");
        document.put("kind", "Agent");
        document.put("metadata", metadata);
        document.put("spec", spec);

        if (!errors.isEmpty()) {
            throw new ForgeException("AGENT_SPEC_INVALID", org.springframework.http.HttpStatus.BAD_REQUEST,
                    "Agent 定义校验失败：" + errors.get(0).message(), errors);
        }
        return document;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    public static boolean validKey(String key) {
        return key != null && KEY_PATTERN.matcher(key).matches();
    }
}

package com.forge.api.app;

import com.forge.contracts.app.AppTriggerView;
import com.forge.contracts.app.AppValidationView;
import com.forge.contracts.app.AppValidationView.Issue;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 应用定义校验。error 阻断发布，warning 允许发布但会在控制台与部署记录中展示。
 * 只校验平台可控的结构；知识库存在性属于运行时域，按 warning 标注，不伪造通过。
 */
@Component
public class AppSpecValidator {

    private static final Pattern KEY = Pattern.compile("^[a-z][a-z0-9-]{2,31}$");
    private static final Pattern CRON = Pattern.compile("^\\s*\\S+(\\s+\\S+){4,5}\\s*$");
    private static final Pattern CPU = Pattern.compile("^(\\d+(\\.\\d+)?|\\d+m)$");
    private static final Pattern MEMORY = Pattern.compile("^\\d+(Mi|Gi|M|G)$");
    private static final Set<String> PAGE_TYPES = Set.of("chat", "form", "ticket");
    private static final Set<String> VISIBILITIES = Set.of("private", "roles", "tenant");
    private static final Set<String> ENVIRONMENTS = Set.of("dev", "staging", "prod");

    private final AppStore store;

    public AppSpecValidator(AppStore store) {
        this.store = store;
    }

    public AppValidationView validate(Map<String, Object> document) {
        List<Issue> issues = new ArrayList<>();
        if (document == null || document.isEmpty()) {
            return result(List.of(Issue.error("APP_SPEC_REQUIRED", "spec", "应用定义不能为空")));
        }
        if (!"forge/v1".equals(asString(document.get("apiVersion")))) {
            issues.add(Issue.error("APP_API_VERSION_INVALID", "apiVersion", "apiVersion 必须是 forge/v1"));
        }
        if (!"App".equals(asString(document.get("kind")))) {
            issues.add(Issue.error("APP_KIND_INVALID", "kind", "kind 必须是 App"));
        }
        Map<String, Object> metadata = asMap(document.get("metadata"));
        String key = asString(metadata.get("key"));
        if (key == null || !KEY.matcher(key).matches()) {
            issues.add(Issue.error("APP_KEY_INVALID", "metadata.key",
                    "应用 key 需匹配 ^[a-z][a-z0-9-]{2,31}$"));
        }
        if (blank(asString(metadata.get("name")))) {
            issues.add(Issue.error("APP_NAME_REQUIRED", "metadata.name", "应用名称不能为空"));
        }

        Map<String, Object> spec = asMap(document.get("spec"));
        if (spec.isEmpty()) {
            issues.add(Issue.error("APP_SPEC_REQUIRED", "spec", "应用定义缺少 spec"));
        }
        validatePages(spec, issues);
        validatePermissions(spec, issues);
        validateTriggers(spec, issues);
        validateReferences(spec, issues);
        validateResources(spec, issues);
        validateEnvironments(spec, issues);
        return result(issues);
    }

    public Map<String, Object> specOf(Map<String, Object> document) {
        return asMap(document == null ? null : document.get("spec"));
    }

    public List<AppTriggerView> triggersOf(Map<String, Object> document) {
        List<AppTriggerView> result = new ArrayList<>();
        for (Object item : asList(specOf(document).get("triggers"))) {
            Map<String, Object> trigger = asMap(item);
            String type = asString(trigger.get("type"));
            String key = asString(trigger.get("key"));
            Object enabled = trigger.get("enabled");
            result.add(new AppTriggerView(type, key, asMap(trigger.get("config")),
                    enabled == null || Boolean.parseBoolean(enabled.toString())));
        }
        return result;
    }

    private void validatePages(Map<String, Object> spec, List<Issue> issues) {
        List<Object> pages = asList(spec.get("pages"));
        if (pages.isEmpty()) {
            issues.add(Issue.error("APP_PAGE_REQUIRED", "spec.pages", "至少需要配置一个页面"));
            return;
        }
        if (pages.size() > 10) {
            issues.add(Issue.error("APP_PAGE_TOO_MANY", "spec.pages", "页面数量不能超过 10 个"));
        }
        Set<String> keys = new HashSet<>();
        for (int index = 0; index < pages.size(); index++) {
            Map<String, Object> page = asMap(pages.get(index));
            String prefix = "spec.pages[" + index + "]";
            String pageKey = asString(page.get("key"));
            if (blank(pageKey)) {
                issues.add(Issue.error("APP_PAGE_KEY_REQUIRED", prefix + ".key", "页面 key 不能为空"));
            } else if (!keys.add(pageKey)) {
                issues.add(Issue.error("APP_PAGE_KEY_DUPLICATED", prefix + ".key", "页面 key 重复：" + pageKey));
            }
            String type = asString(page.get("type"));
            if (!PAGE_TYPES.contains(type)) {
                issues.add(Issue.error("APP_PAGE_TYPE_INVALID", prefix + ".type",
                        "页面类型只能是 chat/form/ticket"));
                continue;
            }
            if (blank(asString(page.get("title")))) {
                issues.add(Issue.error("APP_PAGE_TITLE_REQUIRED", prefix + ".title", "页面标题不能为空"));
            }
            Map<String, Object> config = asMap(page.get("config"));
            if ("chat".equals(type)) {
                List<Object> questions = asList(config.get("suggestedQuestions"));
                if (questions.size() > 8) {
                    issues.add(Issue.warning("APP_CHAT_QUESTIONS_TOO_MANY", prefix + ".config.suggestedQuestions",
                            "推荐问题超过 8 条，建议精简"));
                }
                if (blank(asString(config.get("welcome")))) {
                    issues.add(Issue.warning("APP_CHAT_WELCOME_EMPTY", prefix + ".config.welcome",
                            "未配置欢迎语，部署后页面将使用默认文案"));
                }
            } else if ("form".equals(type)) {
                List<Object> fields = asList(config.get("fields"));
                if (fields.isEmpty()) {
                    issues.add(Issue.error("APP_FORM_FIELDS_REQUIRED", prefix + ".config.fields",
                            "表单页面至少需要一个字段"));
                }
                for (int fieldIndex = 0; fieldIndex < fields.size(); fieldIndex++) {
                    Map<String, Object> field = asMap(fields.get(fieldIndex));
                    if (blank(asString(field.get("key"))) || blank(asString(field.get("label")))) {
                        issues.add(Issue.error("APP_FORM_FIELD_INVALID",
                                prefix + ".config.fields[" + fieldIndex + "]",
                                "表单字段必须包含 key 与 label"));
                    }
                }
            } else {
                if (asList(config.get("categories")).isEmpty()) {
                    issues.add(Issue.warning("APP_TICKET_CATEGORY_EMPTY", prefix + ".config.categories",
                            "未配置工单分类，部署后将使用默认分类"));
                }
            }
        }
    }

    private void validatePermissions(Map<String, Object> spec, List<Issue> issues) {
        Map<String, Object> permissions = asMap(spec.get("permissions"));
        String visibility = asString(permissions.get("visibility"));
        if (visibility == null) {
            issues.add(Issue.error("APP_VISIBILITY_REQUIRED", "spec.permissions.visibility",
                    "必须配置可见范围"));
        } else if (!VISIBILITIES.contains(visibility)) {
            issues.add(Issue.error("APP_VISIBILITY_INVALID", "spec.permissions.visibility",
                    "可见范围只能是 private/roles/tenant"));
        }
        List<Object> roles = asList(permissions.get("roles"));
        if ("roles".equals(visibility) && roles.isEmpty()) {
            issues.add(Issue.error("APP_ROLES_REQUIRED", "spec.permissions.roles",
                    "可见范围为 roles 时至少需要一个角色"));
        }
        if (Boolean.TRUE.equals(permissions.get("allowAnonymous")) && "private".equals(visibility)) {
            issues.add(Issue.error("APP_ANONYMOUS_CONFLICT", "spec.permissions.allowAnonymous",
                    "private 应用不允许匿名访问"));
        }
    }

    private void validateTriggers(Map<String, Object> spec, List<Issue> issues) {
        Set<String> keys = new HashSet<>();
        List<Object> triggers = asList(spec.get("triggers"));
        if (triggers.size() > 20) {
            issues.add(Issue.error("APP_TRIGGER_TOO_MANY", "spec.triggers", "触发器数量不能超过 20 个"));
        }
        for (int index = 0; index < triggers.size(); index++) {
            Map<String, Object> trigger = asMap(triggers.get(index));
            String prefix = "spec.triggers[" + index + "]";
            String type = asString(trigger.get("type"));
            String key = asString(trigger.get("key"));
            if (blank(key)) {
                issues.add(Issue.error("APP_TRIGGER_KEY_REQUIRED", prefix + ".key", "触发器 key 不能为空"));
            } else if (!keys.add(key)) {
                issues.add(Issue.error("APP_TRIGGER_KEY_DUPLICATED", prefix + ".key", "触发器 key 重复：" + key));
            }
            Map<String, Object> config = asMap(trigger.get("config"));
            switch (type == null ? "" : type) {
                case "webhook" -> {
                    String auth = asString(config.get("auth"));
                    if (auth != null && !List.of("hmac", "none").contains(auth)) {
                        issues.add(Issue.error("APP_WEBHOOK_AUTH_INVALID", prefix + ".config.auth",
                                "webhook 鉴权只支持 hmac/none"));
                    }
                    if (auth == null) {
                        issues.add(Issue.warning("APP_WEBHOOK_AUTH_EMPTY", prefix + ".config.auth",
                                "未声明 webhook 鉴权方式，接入前必须补充 HMAC"));
                    }
                }
                case "schedule" -> {
                    String cron = asString(config.get("cron"));
                    if (cron == null || !CRON.matcher(cron).matches()) {
                        issues.add(Issue.error("APP_SCHEDULE_CRON_INVALID", prefix + ".config.cron",
                                "定时触发器需要 5 或 6 段 cron 表达式"));
                    }
                    if (blank(asString(config.get("timezone")))) {
                        issues.add(Issue.warning("APP_SCHEDULE_TIMEZONE_EMPTY", prefix + ".config.timezone",
                                "未配置时区，默认使用 Asia/Shanghai"));
                    }
                }
                case "channel" -> {
                    if (blank(asString(config.get("ref")))) {
                        issues.add(Issue.error("APP_CHANNEL_REF_REQUIRED", prefix + ".config.ref",
                                "渠道触发器需要 ref，例如 feishu:sales-bot"));
                    }
                }
                case "event" -> {
                    if (blank(asString(config.get("event")))) {
                        issues.add(Issue.warning("APP_EVENT_NAME_EMPTY", prefix + ".config.event",
                                "未声明平台事件名，触发时不会命中"));
                    }
                }
                default -> issues.add(Issue.error("APP_TRIGGER_TYPE_INVALID", prefix + ".type",
                        "触发器类型只能是 webhook/schedule/channel/event"));
            }
        }
    }

    private void validateReferences(Map<String, Object> spec, List<Issue> issues) {
        String agentRef = asString(spec.get("agentRef"));
        if (agentRef != null && !agentRef.isBlank()) {
            AppRows.AgentRefRow agent = store.findAgentByKey(agentRef.trim());
            if (agent == null) {
                issues.add(Issue.error("APP_AGENT_NOT_FOUND", "spec.agentRef",
                        "Agent 不存在或不属于当前租户：" + agentRef));
            } else if (!"active".equals(agent.status())) {
                issues.add(Issue.error("APP_AGENT_ARCHIVED", "spec.agentRef", "Agent 已归档：" + agentRef));
            } else if (agent.publishedVersion() == null) {
                issues.add(Issue.error("APP_AGENT_NOT_PUBLISHED", "spec.agentRef",
                        "Agent 没有已发布版本，应用只能引用已发布 Agent：" + agentRef));
            }
        }
        String kbRef = asString(spec.get("knowledgeBaseRef"));
        if (kbRef != null && kbRef.isBlank()) {
            issues.add(Issue.error("APP_KB_REF_INVALID", "spec.knowledgeBaseRef", "知识库引用不能为空白"));
        } else if (kbRef != null && !kbRef.matches("^(kb:)?[0-9a-fA-F-]{32,36}$")) {
            issues.add(Issue.warning("APP_KB_REF_UNVERIFIED", "spec.knowledgeBaseRef",
                    "知识库引用格式未识别，将在运行时校验"));
        }
        if ((agentRef == null || agentRef.isBlank()) && (kbRef == null || kbRef.isBlank())) {
            issues.add(Issue.warning("APP_CAPABILITY_EMPTY", "spec",
                    "未绑定 Agent 或知识库，应用只提供入口页面"));
        }
    }

    private void validateResources(Map<String, Object> spec, List<Issue> issues) {
        Map<String, Object> resources = asMap(spec.get("resources"));
        if (resources.isEmpty()) {
            return;
        }
        String cpu = asString(resources.get("cpu"));
        if (cpu != null && !CPU.matcher(cpu).matches()) {
            issues.add(Issue.error("APP_CPU_INVALID", "spec.resources.cpu", "CPU 规格格式不合法"));
        }
        String memory = asString(resources.get("memory"));
        if (memory != null && !MEMORY.matcher(memory).matches()) {
            issues.add(Issue.error("APP_MEMORY_INVALID", "spec.resources.memory",
                    "内存规格需形如 256Mi / 1Gi"));
        }
        Integer minReplicas = asInt(resources.get("minReplicas"));
        Integer maxReplicas = asInt(resources.get("maxReplicas"));
        if (minReplicas != null && (minReplicas < 0 || minReplicas > 20)) {
            issues.add(Issue.error("APP_REPLICAS_INVALID", "spec.resources.minReplicas",
                    "minReplicas 必须在 0-20 之间"));
        }
        if (maxReplicas != null && (maxReplicas < 1 || maxReplicas > 50)) {
            issues.add(Issue.error("APP_REPLICAS_INVALID", "spec.resources.maxReplicas",
                    "maxReplicas 必须在 1-50 之间"));
        }
        if (minReplicas != null && maxReplicas != null && minReplicas > maxReplicas) {
            issues.add(Issue.error("APP_REPLICAS_CONFLICT", "spec.resources",
                    "minReplicas 不能大于 maxReplicas"));
        }
    }

    private void validateEnvironments(Map<String, Object> spec, List<Issue> issues) {
        for (Object environment : asList(spec.get("environments"))) {
            if (!ENVIRONMENTS.contains(String.valueOf(environment))) {
                issues.add(Issue.error("APP_ENV_INVALID", "spec.environments",
                        "环境只能是 dev/staging/prod"));
            }
        }
    }

    private AppValidationView result(List<Issue> issues) {
        boolean valid = issues.stream().noneMatch(issue -> "error".equals(issue.level()));
        return new AppValidationView(valid, issues);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    public static List<Object> asList(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : List.of();
    }

    public static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Integer asInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? null : Integer.valueOf(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}

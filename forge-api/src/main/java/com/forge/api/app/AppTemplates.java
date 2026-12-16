package com.forge.api.app;

import com.forge.common.error.ForgeException;
import com.forge.contracts.app.AppTemplateView;
import com.forge.contracts.app.AppTriggerView;
import com.forge.contracts.app.CreateAppRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 创建向导模板：把「选择 Agent/知识库 + 页面类型 + 权限 + 触发器」组合成 forge/v1 应用定义。
 * 模板只做结构拼装，不做能力调用；预览与部署都消费同一份 spec。
 */
@Component
public class AppTemplates {

    public static final String QA = "qa_assistant";
    public static final String FORM = "form_intake";
    public static final String TICKET = "ticket_entry";

    private final List<AppTemplateView> templates = List.of(
            new AppTemplateView(QA, "问答助手", "基于已有 Agent 或知识库的问答入口，支持推荐问题与渠道触发。",
                    "chat", List.of("agent", "knowledgeBase", "channel"),
                    List.of(AppTriggerView.channel("channel-entry", "web:default")),
                    defaultSpec(QA, "问答助手", "chat",
                            List.of(AppTriggerView.channel("channel-entry", "web:default")))),
            new AppTemplateView(FORM, "表单收集", "面向业务人员的表单入口，提交后通过 Webhook 触发后续流程。",
                    "form", List.of("form", "webhook"),
                    List.of(AppTriggerView.webhook("form-submit")),
                    defaultSpec(FORM, "表单收集", "form",
                            List.of(AppTriggerView.webhook("form-submit")))),
            new AppTemplateView(TICKET, "工单入口", "把用户问题转成工单，复用现有工单队列与 SLA，支持渠道入口。",
                    "ticket", List.of("ticket", "webhook", "channel"),
                    List.of(AppTriggerView.webhook("ticket-created"),
                            AppTriggerView.channel("ticket-channel", "feishu:support")),
                    defaultSpec(TICKET, "工单入口", "ticket",
                            List.of(AppTriggerView.webhook("ticket-created"),
                                    AppTriggerView.channel("ticket-channel", "feishu:support")))));

    public List<AppTemplateView> list() {
        return templates;
    }

    public AppTemplateView require(String templateKey) {
        return templates.stream()
                .filter(template -> template.key().equals(templateKey))
                .findFirst()
                .orElseThrow(() -> ForgeException.badRequest("APP_TEMPLATE_NOT_FOUND",
                        "未知创建模板：" + templateKey));
    }

    /** 模板 + 向导输入 → 完整 forge/v1 应用定义。 */
    public Map<String, Object> build(AppTemplateView template, CreateAppRequest request) {
        String pageType = request.pageType() == null ? template.pageType() : request.pageType();
        String visibility = request.visibility() == null ? "tenant" : request.visibility();
        List<String> roles = request.roles() == null ? List.of() : request.roles().stream()
                .filter(role -> role != null && !role.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        boolean anonymous = Boolean.TRUE.equals(request.allowAnonymous());
        List<AppTriggerView> triggers = request.triggers() == null
                ? template.defaultTriggers() : request.triggers();

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("key", request.key());
        metadata.put("name", request.name());
        metadata.put("description", request.description());

        Map<String, Object> spec = new LinkedHashMap<>();
        if (hasText(request.agentRef())) {
            spec.put("agentRef", request.agentRef().trim());
        }
        if (hasText(request.knowledgeBaseRef())) {
            spec.put("knowledgeBaseRef", request.knowledgeBaseRef().trim());
        }
        spec.put("pages", List.of(page(pageType, request.name(), request.agentRef(),
                request.knowledgeBaseRef())));
        spec.put("permissions", permissions(visibility, roles, anonymous));
        spec.put("triggers", triggerMaps(triggers));
        spec.put("resources", resources());
        spec.put("environments", List.of("dev", "staging", "prod"));

        Map<String, Object> document = new LinkedHashMap<>();
        document.put("apiVersion", "forge/v1");
        document.put("kind", "App");
        document.put("metadata", metadata);
        document.put("spec", spec);
        return document;
    }

    public static Map<String, Object> permissions(String visibility, List<String> roles, boolean anonymous) {
        Map<String, Object> permissions = new LinkedHashMap<>();
        permissions.put("visibility", visibility);
        permissions.put("roles", new ArrayList<>(roles));
        permissions.put("allowAnonymous", anonymous);
        return permissions;
    }

    public static List<Map<String, Object>> triggerMaps(List<AppTriggerView> triggers) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (AppTriggerView trigger : triggers) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", trigger.type());
            item.put("key", trigger.key());
            if (trigger.config() != null && !trigger.config().isEmpty()) {
                item.put("config", trigger.config());
            }
            item.put("enabled", trigger.enabledOrDefault());
            result.add(item);
        }
        return result;
    }

    public static Map<String, Object> resources() {
        Map<String, Object> resources = new LinkedHashMap<>();
        resources.put("cpu", "0.25");
        resources.put("memory", "256Mi");
        resources.put("minReplicas", 1);
        resources.put("maxReplicas", 1);
        return resources;
    }

    public static Map<String, Object> page(String type, String title, String agentRef, String knowledgeBaseRef) {
        Map<String, Object> config = new LinkedHashMap<>();
        switch (type) {
            case "chat" -> {
                config.put("welcome", "你好，我是" + title + "，可以帮你查资料或转人工。");
                config.put("suggestedQuestions", List.of("本周有哪些待跟进事项？", "帮我查一下最新制度"));
                if (hasText(agentRef)) {
                    config.put("agentRef", agentRef.trim());
                }
                if (hasText(knowledgeBaseRef)) {
                    config.put("knowledgeBaseRef", knowledgeBaseRef.trim());
                }
            }
            case "form" -> {
                config.put("submitLabel", "提交");
                config.put("fields", List.of(
                        field("name", "姓名", "text", true),
                        field("contact", "联系方式", "text", true),
                        field("detail", "需求描述", "textarea", false)));
                config.put("note", "提交动作由 Webhook 触发器接管，平台不在页面内伪造提交成功。");
            }
            case "ticket" -> {
                config.put("categories", List.of("咨询", "故障", "投诉", "其他"));
                config.put("slaHint", "按工单优先级执行现有 SLA");
                config.put("note", "入口复用工单队列；创建后可在控制台工单工作台跟进。");
            }
            default -> throw ForgeException.badRequest("APP_PAGE_TYPE_INVALID", "不支持的页面类型：" + type);
        }
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("key", "main");
        page.put("type", type);
        page.put("title", title);
        page.put("config", config);
        return page;
    }

    private static Map<String, Object> field(String key, String label, String type, boolean required) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("key", key);
        field.put("label", label);
        field.put("type", type);
        field.put("required", required);
        return field;
    }

    private static Map<String, Object> defaultSpec(String templateKey, String name, String pageType,
                                                   List<AppTriggerView> triggers) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("key", templateKey.replace('_', '-'));
        metadata.put("name", name);
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("pages", List.of(page(pageType, name, null, null)));
        spec.put("permissions", permissions("tenant", List.of(), false));
        spec.put("triggers", triggerMaps(triggers));
        spec.put("resources", resources());
        spec.put("environments", List.of("dev", "staging", "prod"));
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("apiVersion", "forge/v1");
        document.put("kind", "App");
        document.put("metadata", metadata);
        document.put("spec", spec);
        return document;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}

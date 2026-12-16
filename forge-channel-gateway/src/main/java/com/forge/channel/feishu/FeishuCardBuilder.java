package com.forge.channel.feishu;

import com.forge.channel.message.ChannelRuntimeClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 飞书交互卡片构建。群内答案限制更短（400 字、1 条引用），单聊可展开；
 * 卡片按钮的 value 只带动作、工单/会话 ID 等最小上下文，权限由运行时二次校验。
 */
@Component
public class FeishuCardBuilder {

    public Map<String, Object> answerCard(String answer, List<ChannelRuntimeClient.Citation> citations,
                                          boolean group, String sessionId, String messageId,
                                          String consoleBaseUrl) {
        String text = answer == null ? "" : answer;
        int limit = group ? 400 : 1200;
        boolean truncated = text.length() > limit;
        if (truncated) {
            text = text.substring(0, limit) + "…";
        }
        List<Object> elements = new ArrayList<>();
        elements.add(div(text));
        if (citations != null && !citations.isEmpty()) {
            int max = group ? 1 : 2;
            StringBuilder sources = new StringBuilder("**参考依据**\n");
            for (int i = 0; i < Math.min(max, citations.size()); i += 1) {
                ChannelRuntimeClient.Citation citation = citations.get(i);
                sources.append(i + 1).append(". ")
                        .append(citation.documentTitle() == null ? "知识文档" : citation.documentTitle());
                if (citation.snippet() != null && !citation.snippet().isBlank() && !group) {
                    String snippet = citation.snippet().strip();
                    if (snippet.length() > 120) {
                        snippet = snippet.substring(0, 120) + "…";
                    }
                    sources.append("\n").append(snippet);
                }
                sources.append("\n");
            }
            elements.add(div(sources.toString().strip()));
        }
        List<Map<String, Object>> actions = new ArrayList<>();
        if (messageId != null) {
            actions.add(button("有帮助", "primary", Map.of("action", "feedback_positive",
                    "messageId", messageId)));
            actions.add(button("没帮助", "default", Map.of("action", "feedback_negative",
                    "messageId", messageId, "reason", "irrelevant")));
        }
        actions.add(button("转人工", "danger", Map.of("action", "ticket_form",
                "sessionId", sessionId == null ? "" : sessionId, "group", group,
                "messageId", messageId == null ? "" : messageId)));
        if (truncated) {
            actions.add(linkButton("查看详情", consoleBaseUrl + "/ask"));
        }
        elements.add(actions(actions));
        return card("Forge 助手 · 企业知识问答", truncated ? "orange" : "blue", elements);
    }

    public Map<String, Object> bindingCard(String reason, String consoleBaseUrl) {
        String detail = switch (reason == null ? "" : reason) {
            case "contact_unavailable" -> "飞书通讯录暂时不可用，无法校验身份，请稍后再试。";
            case "profile_incomplete" -> "飞书账号缺少工号、邮箱与手机号，无法自动匹配。";
            case "auto_bind_disabled" -> "本租户关闭了自动绑定，请联系管理员在控制台完成绑定。";
            default -> "没有找到对应的平台账号，请联系管理员核对工号、企业邮箱或手机号。";
        };
        List<Object> elements = new ArrayList<>();
        elements.add(div("**需要先绑定身份**\n" + detail
                + "\n\n绑定后即可提问、转工单。未绑定前不会返回任何知识内容。"));
        elements.add(actions(List.of(
                button("重新检测绑定", "primary", Map.of("action", "identity_retry")),
                linkButton("去控制台查看", consoleBaseUrl + "/settings/channels"))));
        return card("身份绑定", "orange", elements);
    }

    public Map<String, Object> groupUnauthorizedCard() {
        return card("本群尚未开通", "orange", List.of(
                div("请群管理员在 Forge 控制台「渠道配置」中授权本群后再试。\n未授权群不会返回任何知识内容。")));
    }

    public Map<String, Object> ticketReceiptCard(ChannelRuntimeClient.TicketSnapshot ticket,
                                                 String consoleBaseUrl) {
        List<Object> elements = new ArrayList<>();
        elements.add(div(ticketSummary(ticket)));
        elements.add(actions(List.of(
                linkButton("查看详情", consoleBaseUrl + "/service/tickets/" + ticket.id()),
                button("补充说明", "default", Map.of("action", "ticket_comment_form",
                        "ticketId", ticket.id())))));
        return card("工单已创建 · " + ticket.ticketNo(), "green", elements);
    }

    public Map<String, Object> ticketProgressCard(ChannelRuntimeClient.TicketSnapshot ticket,
                                                  String eventType, String actorName,
                                                  String publicComment, String consoleBaseUrl,
                                                  boolean requesterView) {
        List<Object> elements = new ArrayList<>();
        elements.add(div(ticketSummary(ticket)));
        if (publicComment != null && !publicComment.isBlank()) {
            String comment = publicComment.length() > 300
                    ? publicComment.substring(0, 300) + "…" : publicComment;
            elements.add(div("**最新回复**\n" + comment));
        }
        List<Map<String, Object>> actions = new ArrayList<>();
        actions.add(linkButton("查看详情", consoleBaseUrl + "/service/tickets/" + ticket.id()));
        if (requesterView) {
            if ("pending_confirm".equals(ticket.status()) || "resolved".equals(ticket.status())) {
                actions.add(button("确认解决", "primary", Map.of("action", "ticket_confirm",
                        "ticketId", ticket.id())));
                actions.add(button("未解决", "danger", Map.of("action", "ticket_reopen",
                        "ticketId", ticket.id())));
            }
        } else {
            if (ticket.assigneeId() == null && "pending".equals(ticket.status())) {
                actions.add(button("领取工单", "primary", Map.of("action", "ticket_claim",
                        "ticketId", ticket.id())));
            }
            if (ticket.assigneeId() != null && "in_progress".equals(ticket.status())) {
                actions.add(button("标记解决", "primary", Map.of("action", "ticket_resolve",
                        "ticketId", ticket.id())));
            }
        }
        actions.add(button("添加备注", "default", Map.of("action", "ticket_comment_form",
                "ticketId", ticket.id())));
        elements.add(actions(actions));
        String title = switch (eventType == null ? "" : eventType) {
            case "ticket.assigned" -> "工单已指派";
            case "ticket.commented" -> "工单有新回复";
            case "ticket.status_changed" -> "工单状态更新";
            default -> "工单进展";
        };
        return card(title + " · " + ticket.ticketNo(), "blue", elements);
    }

    public Map<String, Object> ticketFormCard(String sessionId, boolean group, String messageId,
                                              String chatId, String question) {
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("tag", "form");
        form.put("name", "ticket_form");
        List<Object> fields = new ArrayList<>();
        Map<String, Object> typeField = new LinkedHashMap<>();
        typeField.put("tag", "select_static");
        typeField.put("name", "type");
        typeField.put("placeholder", Map.of("tag", "plain_text", "content", "问题类型"));
        typeField.put("options", List.of(
                option("consult", "咨询"), option("incident", "故障"),
                option("request", "需求"), option("complaint", "投诉"), option("other", "其他")));
        fields.add(typeField);
        Map<String, Object> descField = new LinkedHashMap<>();
        descField.put("tag", "input");
        descField.put("name", "description");
        descField.put("placeholder", Map.of("tag", "plain_text", "content", "一句话补充（可选）"));
        fields.add(descField);
        form.put("elements", fields);
        Map<String, Object> submit = button("提交工单", "primary", Map.of("action", "ticket_create_submit",
                "sessionId", sessionId == null ? "" : sessionId, "group", group,
                "messageId", messageId == null ? "" : messageId, "chatId", chatId == null ? "" : chatId,
                "question", question == null ? "" : question));
        submit.put("form_action_type", "submit");
        submit.put("name", "submit");
        Map<String, Object> formAction = Map.of("tag", "action", "actions", List.of(submit));
        return card("转人工 · 创建工单", "orange", List.of(
                div("请选择问题类型并补充一句话，提交后可在 Forge 工单工作台跟进。"),
                form, formAction));
    }

    public Map<String, Object> commentFormCard(String ticketId) {
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("tag", "form");
        form.put("name", "comment_form");
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("tag", "input");
        input.put("name", "comment");
        input.put("placeholder", Map.of("tag", "plain_text", "content", "补充说明（公开可见）"));
        form.put("elements", List.of(input));
        Map<String, Object> submit = button("提交备注", "primary",
                Map.of("action", "ticket_comment_submit", "ticketId", ticketId));
        submit.put("form_action_type", "submit");
        submit.put("name", "submit");
        return card("工单补充说明", "blue", List.of(
                div("备注对提交人与坐席可见，请勿填写敏感信息。"),
                form, Map.of("tag", "action", "actions", List.of(submit))));
    }

    public Map<String, Object> simpleCard(String title, String content, String template) {
        return card(title, template, List.of(div(content)));
    }

    public String ticketSummary(ChannelRuntimeClient.TicketSnapshot ticket) {
        StringBuilder builder = new StringBuilder();
        builder.append("**工单号**：").append(ticket.ticketNo()).append('\n');
        builder.append("**标题**：").append(ticket.title()).append('\n');
        builder.append("**状态**：").append(statusLabel(ticket.status()))
                .append(" · **优先级**：").append(ticket.priority());
        if (ticket.assigneeName() != null && !ticket.assigneeName().isBlank()) {
            builder.append('\n').append("**处理人**：").append(ticket.assigneeName());
        }
        if (ticket.groupName() != null && !ticket.groupName().isBlank()) {
            builder.append('\n').append("**处理组**：").append(ticket.groupName());
        }
        return builder.toString();
    }

    private String statusLabel(String status) {
        if (status == null) {
            return "—";
        }
        return switch (status) {
            case "pending" -> "待处理";
            case "in_progress" -> "处理中";
            case "pending_approval" -> "待审批";
            case "pending_confirm" -> "待确认";
            case "resolved" -> "已解决";
            case "closed" -> "已关闭";
            case "transferred" -> "已转出";
            default -> status;
        };
    }

    private Map<String, Object> option(String value, String label) {
        return Map.of("text", Map.of("tag", "plain_text", "content", label), "value", value);
    }

    private Map<String, Object> card(String title, String template, List<Object> elements) {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("config", Map.of("wide_screen_mode", true));
        card.put("header", Map.of("template", template,
                "title", Map.of("tag", "plain_text", "content", title)));
        card.put("elements", elements);
        return card;
    }

    private Map<String, Object> div(String markdown) {
        return Map.of("tag", "div", "text", Map.of("tag", "lark_md", "content", markdown));
    }

    private Map<String, Object> actions(List<Map<String, Object>> buttons) {
        return Map.of("tag", "action", "actions", buttons);
    }

    private Map<String, Object> button(String text, String type, Map<String, Object> value) {
        Map<String, Object> button = new LinkedHashMap<>();
        button.put("tag", "button");
        button.put("text", Map.of("tag", "plain_text", "content", text));
        button.put("type", type);
        button.put("value", value);
        return button;
    }

    private Map<String, Object> linkButton(String text, String url) {
        Map<String, Object> button = new LinkedHashMap<>();
        button.put("tag", "button");
        button.put("text", Map.of("tag", "plain_text", "content", text));
        button.put("type", "default");
        button.put("url", url);
        return button;
    }
}

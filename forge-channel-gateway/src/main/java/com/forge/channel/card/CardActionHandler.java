package com.forge.channel.card;

import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.config.ChannelProperties;
import com.forge.channel.feishu.FeishuCardBuilder;
import com.forge.channel.feishu.FeishuEventParser;
import com.forge.channel.identity.ChannelIdentityService;
import com.forge.channel.message.ChannelConversationService;
import com.forge.channel.message.ChannelRuntimeClient;
import com.forge.channel.outbound.ChannelOutboundService;
import com.forge.common.error.ErrorCodes;
import com.forge.common.tenant.TenantContext;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 飞书卡片按钮回调。按钮动作复用运行时工单接口（指派、状态、评论）与问答反馈接口，
 * 角色由 forge-api 实时解析并通过 X-Forge-Roles 转发，运行时再做一次权限校验。
 */
@Component
public class CardActionHandler {

    private static final Logger log = LoggerFactory.getLogger(CardActionHandler.class);

    private final ChannelIdentityService identityService;
    private final ChannelRuntimeClient runtimeClient;
    private final ChannelOutboundService outboundService;
    private final ChannelConversationService conversationService;
    private final FeishuCardBuilder cardBuilder;
    private final ChannelAuditClient auditClient;
    private final ChannelProperties properties;

    public CardActionHandler(ChannelIdentityService identityService, ChannelRuntimeClient runtimeClient,
                             ChannelOutboundService outboundService,
                             ChannelConversationService conversationService,
                             FeishuCardBuilder cardBuilder, ChannelAuditClient auditClient,
                             ChannelProperties properties) {
        this.identityService = identityService;
        this.runtimeClient = runtimeClient;
        this.outboundService = outboundService;
        this.conversationService = conversationService;
        this.cardBuilder = cardBuilder;
        this.auditClient = auditClient;
        this.properties = properties;
    }

    public CardResponse handle(TenantContext tenant, ChannelAppConfig app,
                               FeishuEventParser.CardAction action, String eventId) {
        ChannelIdentityService.BoundIdentity identity;
        try {
            identity = identityService.resolveByOpenId(tenant, app, action.openId(), action.unionId());
        } catch (ChannelIdentityService.UnboundIdentityException ex) {
            if ("identity_retry".equals(action.action())) {
                try {
                    identity = identityService.retry(tenant, app, action.openId(), action.unionId());
                    auditClient.record(tenant, action.openId(), "channel.identity.retry",
                            "channel_identity", identity.identityId().toString(), "success", null,
                            Map.of("userId", identity.member().id().toString()));
                    return retryBinding(tenant, app, identity, action);
                } catch (ChannelIdentityService.UnboundIdentityException retryEx) {
                    auditClient.record(tenant, action.openId(), "channel.identity.retry",
                            "channel_identity", retryEx.identityId() == null ? null
                                    : retryEx.identityId().toString(), "denied", retryEx.reason(), Map.of());
                    return new CardResponse("error", "仍未匹配到平台账号，请联系管理员核对工号、邮箱或手机号。",
                            cardBuilder.bindingCard(retryEx.reason(), properties.consoleBaseUrl()));
                }
            }
            return new CardResponse("error", "请先在 Forge 控制台完成身份绑定后再操作。",
                    cardBuilder.bindingCard(ex.reason(), properties.consoleBaseUrl()));
        }
        try {
            CardResponse response = dispatch(tenant, app, identity, action);
            audit(tenant, action, identity, "success", null);
            return response;
        } catch (ChannelRuntimeClient.RuntimeApiException ex) {
            audit(tenant, action, identity, "error", ex.code());
            return new CardResponse("error", safeMessage(ex), null);
        } catch (RuntimeException ex) {
            log.warn("卡片动作处理失败 action={} event={}：{}", action.action(), eventId, ex.getMessage());
            audit(tenant, action, identity, "error", "CARD_ACTION_FAILED");
            return new CardResponse("error", "操作失败，请稍后重试或前往 Forge 处理。", null);
        }
    }

    private CardResponse dispatch(TenantContext tenant, ChannelAppConfig app,
                                  ChannelIdentityService.BoundIdentity identity,
                                  FeishuEventParser.CardAction action) {
        String actionName = action.action();
        String ticketId = action.stringValue("ticketId");
        Set<String> roles = roles(identity);
        return switch (actionName) {
            case "ticket_claim" -> claim(tenant, identity, roles, ticketId);
            case "ticket_start" -> transition(tenant, identity, roles, ticketId, "in_progress", "飞书领取处理");
            case "ticket_resolve" -> transition(tenant, identity, roles, ticketId, "resolved", "飞书标记解决");
            case "ticket_confirm" -> {
                ChannelRuntimeClient.TicketSnapshot ticket = requireTicket(tenant, identity, roles, ticketId);
                requireRequester(ticket, identity);
                yield transition(tenant, identity, roles, ticketId, "resolved", "提交人确认解决");
            }
            case "ticket_reopen" -> {
                ChannelRuntimeClient.TicketSnapshot ticket = requireTicket(tenant, identity, roles, ticketId);
                requireRequester(ticket, identity);
                yield transition(tenant, identity, roles, ticketId, "in_progress", "提交人表示未解决");
            }
            case "ticket_comment_form" -> new CardResponse("info", "请填写备注",
                    cardBuilder.commentFormCard(ticketId));
            case "ticket_comment_submit" -> comment(tenant, identity, roles, action);
            case "ticket_form" -> ticketForm(action);
            case "ticket_create_submit" -> createTicket(tenant, app, identity, roles, action);
            case "feedback_positive", "feedback_negative" -> feedback(tenant, identity, roles, action);
            case "identity_retry" -> retryBinding(tenant, app, identity, action);
            default -> new CardResponse("info", "该操作暂不支持。", null);
        };
    }

    private CardResponse claim(TenantContext tenant, ChannelIdentityService.BoundIdentity identity,
                               Set<String> roles, String ticketId) {
        ChannelRuntimeClient.TicketSnapshot ticket = runtimeClient.assign(tenant, identity.member().id(),
                roles, ticketId, identity.member().id());
        return new CardResponse("success", "已领取工单", cardBuilder.ticketProgressCard(ticket,
                "ticket.assigned", identity.member().displayName(), null,
                properties.consoleBaseUrl(), requesterView(ticket, identity)));
    }

    private CardResponse transition(TenantContext tenant, ChannelIdentityService.BoundIdentity identity,
                                    Set<String> roles, String ticketId, String status, String note) {
        ChannelRuntimeClient.TicketSnapshot ticket = runtimeClient.transition(tenant,
                identity.member().id(), roles, ticketId, status, note);
        return new CardResponse("success", "工单状态已更新", cardBuilder.ticketProgressCard(ticket,
                "ticket.status_changed", identity.member().displayName(), null,
                properties.consoleBaseUrl(), requesterView(ticket, identity)));
    }

    private CardResponse comment(TenantContext tenant, ChannelIdentityService.BoundIdentity identity,
                                 Set<String> roles, FeishuEventParser.CardAction action) {
        String ticketId = action.stringValue("ticketId");
        String body = action.formString("comment");
        if (body == null || body.isBlank()) {
            return new CardResponse("error", "备注不能为空。", null);
        }
        if (body.length() > 5000) {
            return new CardResponse("error", "备注不能超过 5000 字。", null);
        }
        runtimeClient.comment(tenant, identity.member().id(), roles, ticketId, body.strip(), "public");
        ChannelRuntimeClient.TicketSnapshot ticket = requireTicket(tenant, identity, roles, ticketId);
        return new CardResponse("success", "备注已提交", cardBuilder.ticketProgressCard(ticket,
                "ticket.commented", identity.member().displayName(), body.strip(),
                properties.consoleBaseUrl(), requesterView(ticket, identity)));
    }

    private CardResponse ticketForm(FeishuEventParser.CardAction action) {
        String sessionId = action.stringValue("sessionId");
        boolean group = Boolean.parseBoolean(String.valueOf(action.value().get("group")));
        String messageId = action.stringValue("messageId");
        String chatId = action.chatId() != null ? action.chatId() : action.stringValue("chatId");
        return new CardResponse("info", "请填写工单信息", cardBuilder.ticketFormCard(sessionId, group,
                messageId, chatId, null));
    }

    private CardResponse createTicket(TenantContext tenant, ChannelAppConfig app,
                                      ChannelIdentityService.BoundIdentity identity, Set<String> roles,
                                      FeishuEventParser.CardAction action) {
        boolean group = Boolean.parseBoolean(String.valueOf(action.value().get("group")));
        String chatId = action.chatId() != null ? action.chatId() : action.stringValue("chatId");
        String messageId = action.stringValue("messageId");
        String sessionId = blankToNull(action.stringValue("sessionId"));
        String type = blankToNull(action.formString("type"));
        String description = blankToNull(action.formString("description"));
        String question = blankToNull(action.stringValue("question"));
        String messageLink = chatId == null ? null : "https://applink.feishu.cn/client/chat/open?openChatId="
                + URLEncoder.encode(chatId, StandardCharsets.UTF_8) + "&messageId="
                + URLEncoder.encode(messageId == null ? "" : messageId, StandardCharsets.UTF_8);
        ChannelRuntimeClient.CreateTicketCommand command = new ChannelRuntimeClient.CreateTicketCommand(
                identity.member().id(), group ? "feishu_group" : "feishu_dm",
                question == null ? "飞书转人工" : abbreviate(question, 80), description,
                type == null ? "consult" : type, "P2", sessionId, chatId, null, messageId, messageLink);
        ChannelRuntimeClient.TicketSnapshot ticket = runtimeClient.createTicket(tenant,
                identity.member().id(), roles, command);
        if (ticket == null) {
            throw new ChannelRuntimeClient.RuntimeApiException(502, "TICKET_CREATE_FAILED", "工单创建失败");
        }
        String notifyKey = "ticket:" + ticket.id() + ":created:" + identity.member().id();
        outboundService.enqueueCard(tenant, app, receiveId(action, group),
                group ? "chat_id" : "open_id", messageId,
                cardBuilder.ticketReceiptCard(ticket, properties.consoleBaseUrl()), notifyKey,
                "工单已创建：" + ticket.ticketNo());
        return new CardResponse("success", "工单已创建：" + ticket.ticketNo(),
                cardBuilder.ticketReceiptCard(ticket, properties.consoleBaseUrl()));
    }

    private CardResponse feedback(TenantContext tenant, ChannelIdentityService.BoundIdentity identity,
                                  Set<String> roles, FeishuEventParser.CardAction action) {
        String messageId = action.stringValue("messageId");
        if (messageId == null || messageId.isBlank()) {
            return new CardResponse("error", "找不到对应的答案。", null);
        }
        boolean negative = "feedback_negative".equals(action.action());
        runtimeClient.feedback(tenant, identity.member().id(), roles, messageId,
                negative ? "negative" : "positive",
                negative ? (action.stringValue("reason") == null ? "irrelevant"
                        : action.stringValue("reason")) : null);
        return new CardResponse("success", negative ? "已记录，我们会改进答案" : "感谢反馈",
                cardBuilder.simpleCard("反馈已记录", negative
                        ? "已记录「没有帮助」，可以在 Forge 会话中补充原因。" : "已记录「有帮助」。",
                        negative ? "orange" : "green"));
    }

    /** 未绑定用户重新检测：成功则直接重放未绑定前的问题，避免重问。 */
    private CardResponse retryBinding(TenantContext tenant, ChannelAppConfig app,
                                      ChannelIdentityService.BoundIdentity identity,
                                      FeishuEventParser.CardAction action) {
        ChannelIdentityService.PendingQuestion pending = identityService
                .pendingQuestion(tenant, identity.identityId()).orElse(null);
        if (pending == null) {
            return new CardResponse("success", "身份已绑定，可以继续提问。", null);
        }
        try {
            String sessionId = conversationService.ensureSession(tenant, app, identity.member(),
                    pending.chatId(), pending.group(), null);
            ChannelRuntimeClient.AskAnswer answer = runtimeClient.ask(tenant, identity.member().id(),
                    roles(identity), sessionId, pending.question());
            identityService.clearPendingQuestion(tenant, identity.identityId());
            Map<String, Object> card = cardBuilder.answerCard(answer.answer(), answer.citations(),
                    pending.group(), sessionId, answer.messageId(), properties.consoleBaseUrl());
            outboundService.enqueueCard(tenant, app,
                    pending.group() ? pending.chatId() : action.openId(),
                    pending.group() ? "chat_id" : "open_id", action.messageId(),
                    card, null, answer.answer());
            return new CardResponse("success", "身份已绑定，正在回答刚才的问题", null);
        } catch (RuntimeException ex) {
            log.warn("重放待处理问题失败 identity={}：{}", identity.identityId(), ex.getMessage());
            return new CardResponse("error", "身份已绑定，但问题重放失败，请重新提问。", null);
        }
    }

    private ChannelRuntimeClient.TicketSnapshot requireTicket(TenantContext tenant,
                                                              ChannelIdentityService.BoundIdentity identity,
                                                              Set<String> roles, String ticketId) {
        if (ticketId == null || ticketId.isBlank()) {
            throw new ChannelRuntimeClient.RuntimeApiException(400, "TICKET_CONTEXT_MISSING", "缺少工单 ID");
        }
        return runtimeClient.ticket(tenant, identity.member().id(), roles, ticketId);
    }

    private void requireRequester(ChannelRuntimeClient.TicketSnapshot ticket,
                                  ChannelIdentityService.BoundIdentity identity) {
        if (!String.valueOf(identity.member().id()).equals(ticket.requesterId())) {
            throw new ChannelRuntimeClient.RuntimeApiException(403, "FORBIDDEN",
                    "只有工单提交人可以执行该操作");
        }
    }

    private boolean requesterView(ChannelRuntimeClient.TicketSnapshot ticket,
                                  ChannelIdentityService.BoundIdentity identity) {
        return String.valueOf(identity.member().id()).equals(ticket.requesterId());
    }

    private void audit(TenantContext tenant, FeishuEventParser.CardAction action,
                       ChannelIdentityService.BoundIdentity identity, String result, String reason) {
        auditClient.record(tenant, action.openId(), "channel.card.action", "ticket",
                action.stringValue("ticketId"), result, reason,
                Map.of("action", action.action(), "userId", identity.member().id().toString(),
                        "messageId", action.messageId() == null ? "" : action.messageId()));
    }

    private Set<String> roles(ChannelIdentityService.BoundIdentity identity) {
        return identity.member().roles() == null ? Set.of() : Set.copyOf(identity.member().roles());
    }

    private String safeMessage(ChannelRuntimeClient.RuntimeApiException ex) {
        if (ex.status() == 403) {
            return "当前账号无权执行该操作。";
        }
        if (ex.status() == 404) {
            return "工单不存在或无权查看。";
        }
        if (ex.status() == 409) {
            return "工单状态已变化，请刷新卡片后重试。";
        }
        return ex.getMessage() == null ? "操作失败，请稍后重试。" : ex.getMessage();
    }

    private String receiveId(FeishuEventParser.CardAction action, boolean group) {
        return group ? action.chatId() : action.openId();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String abbreviate(String value, int max) {
        return value.length() > max ? value.substring(0, max) : value;
    }

    public record CardResponse(String toastType, String toastContent, Map<String, Object> card) {
    }
}

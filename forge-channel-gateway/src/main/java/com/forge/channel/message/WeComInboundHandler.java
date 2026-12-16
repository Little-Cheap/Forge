package com.forge.channel.message;

import com.forge.channel.app.WeComAppConfig;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.config.ChannelProperties;
import com.forge.channel.config.WeComProperties;
import com.forge.channel.identity.WeComIdentityService;
import com.forge.channel.outbound.WeComOutboundService;
import com.forge.channel.wecom.WeComApiClient;
import com.forge.channel.wecom.WeComEventParser;
import com.forge.channel.wecom.WeComMessageBuilder;
import com.forge.common.tenant.TenantContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 企业微信入站消息处理：过滤事件/非文本/未 @ 的群消息，做身份与会话映射，
 * 复用运行时问答与转人工，最后通过应用消息（markdown/模板卡片）回复。
 *
 * <p>企业微信要求 5 秒内 ACK，问答可能超时，因此回调只做验签落库，
 * 这里在异步线程中先推送「已收到」以外的结果消息，不使用被动回复。
 */
@Component
public class WeComInboundHandler {

    private static final Logger log = LoggerFactory.getLogger(WeComInboundHandler.class);

    private final WeComIdentityService identityService;
    private final ChannelConversationService conversationService;
    private final ChannelRuntimeClient runtimeClient;
    private final WeComOutboundService outboundService;
    private final WeComMessageBuilder messageBuilder;
    private final ChannelAuditClient auditClient;
    private final WeComProperties weComProperties;
    private final ChannelProperties properties;

    public WeComInboundHandler(WeComIdentityService identityService,
                               ChannelConversationService conversationService,
                               ChannelRuntimeClient runtimeClient,
                               WeComOutboundService outboundService,
                               WeComMessageBuilder messageBuilder, ChannelAuditClient auditClient,
                               WeComProperties weComProperties, ChannelProperties properties) {
        this.identityService = identityService;
        this.conversationService = conversationService;
        this.runtimeClient = runtimeClient;
        this.outboundService = outboundService;
        this.messageBuilder = messageBuilder;
        this.auditClient = auditClient;
        this.weComProperties = weComProperties;
        this.properties = properties;
    }

    public String handle(TenantContext tenant, WeComAppConfig app,
                         WeComEventParser.Inbound message) {
        if (WeComRoutingPolicy.isEvent(message.msgType())) {
            return handleEvent(tenant, app, message);
        }
        String botName = app.effectiveBotName(weComProperties.defaultBotName());
        if (message.group() && !WeComRoutingPolicy.mentioned(botName, message.content(),
                message.mentionedList())) {
            audit(tenant, message, "ignored", "not_mentioned");
            return "ignored";
        }
        if (!WeComRoutingPolicy.textSupported(message.msgType())) {
            send(tenant, app, message, "text", messageBuilder.unsupportedHint(message.msgType()),
                    null);
            audit(tenant, message, "ignored", "unsupported_" + message.msgType());
            return "ignored";
        }
        String question = WeComRoutingPolicy.stripMention(message.content(), botName);
        if (question.isBlank()) {
            send(tenant, app, message, "text", "请直接输入你的问题，例如「年假怎么算」。", null);
            audit(tenant, message, "ignored", "empty_text");
            return "ignored";
        }
        if (message.group()) {
            String status = conversationService.groupStatus(tenant, app.id(), app.agentKey(),
                    message.chatId(), app.groupAuthRequired());
            if (!"active".equals(status) || !app.groupAllowed(message.chatId())) {
                send(tenant, app, message, "text", messageBuilder.groupUnauthorized(), null);
                audit(tenant, message, "ignored", "group_unauthorized");
                return "ignored";
            }
        }
        WeComIdentityService.BoundIdentity identity;
        try {
            identity = identityService.resolve(tenant, app, message.fromUser());
        } catch (WeComIdentityService.UnboundIdentityException ex) {
            identityService.recordPendingQuestion(tenant, ex.identityId(), question);
            send(tenant, app, message, "markdown",
                    messageBuilder.bindingGuide(ex.reason(), properties.consoleBaseUrl()), null);
            audit(tenant, message, "ignored", "identity_" + ex.reason());
            return "ignored";
        }
        String conversationId = message.group() ? message.chatId() : message.fromUser();
        String sessionId;
        try {
            sessionId = conversationService.ensureSession(tenant, app.id(), app.agentKey(),
                    app.groupAuthRequired(), identity.member(), conversationId, message.group(),
                    null, "wecom");
        } catch (RuntimeException ex) {
            log.warn("创建企业微信会话失败 tenant={} conv={}：{}", tenant.tenantId(),
                    conversationId, ex.getMessage());
            send(tenant, app, message, "text",
                    "暂时无法开始会话，请稍后重试；如持续失败请联系管理员。", null);
            audit(tenant, message, "failed", "session_create_failed");
            return "failed";
        }
        // 会话绑定建立后再做乱序判断：绑定行不存在时无法比较 last_message_at。
        if (!conversationService.acceptOrder(tenant, app.id(), app.agentKey(), conversationId,
                message.msgId(), message.createTime() * 1000L)) {
            audit(tenant, message, "dropped", "out_of_order");
            return "dropped_out_of_order";
        }
        if (WeComRoutingPolicy.transferRequest(question)) {
            return transfer(tenant, app, message, identity, sessionId);
        }
        try {
            ChannelRuntimeClient.AskAnswer answer = runtimeClient.ask(tenant, identity.member().id(),
                    roles(identity), sessionId, question);
            List<String> segments = messageBuilder.answerSegments(answer.answer(),
                    answer.citations(), message.group(), properties.consoleBaseUrl());
            List<String> bodies = new ArrayList<>();
            for (int index = 0; index < segments.size(); index += 1) {
                bodies.add(segments.size() > 1
                        ? "（" + (index + 1) + "/" + segments.size() + "）\n\n" + segments.get(index)
                        : segments.get(index));
            }
            String type = message.group() ? WeComApiClient.CHAT_ID : WeComApiClient.TO_USER;
            String receiveId = message.group() ? message.chatId() : message.fromUser();
            outboundService.enqueueMarkdownBatch(tenant, app, type, receiveId, message.msgId(),
                    bodies, notifyKey(message, answer));
            audit(tenant, message, "processed", null);
            return "processed";
        } catch (ChannelRuntimeClient.RuntimeApiException ex) {
            send(tenant, app, message, "markdown",
                    ex.getMessage() + "。你可以稍后重试，或回复「转人工」创建工单。", null);
            audit(tenant, message, "failed", "runtime_" + ex.code());
            return "failed";
        } catch (RuntimeException ex) {
            log.warn("企业微信问答失败 tenant={} msg={}：{}", tenant.tenantId(), message.msgId(),
                    ex.getMessage());
            send(tenant, app, message, "text",
                    "问答服务暂不可用，请稍后重试，或回复「转人工」创建工单。", null);
            audit(tenant, message, "failed", "runtime_error");
            return "failed";
        }
    }

    private String handleEvent(TenantContext tenant, WeComAppConfig app,
                               WeComEventParser.Inbound message) {
        String event = message.event() == null ? "" : message.event();
        if ("subscribe".equalsIgnoreCase(event) || "enter_agent".equalsIgnoreCase(event)) {
            String welcome = app.welcomeText() == null || app.welcomeText().isBlank()
                    ? messageBuilder.welcome(app.effectiveBotName(weComProperties.defaultBotName()))
                    : app.welcomeText();
            send(tenant, app, message, "text", welcome, "welcome:" + message.fromUser());
            audit(tenant, message, "processed", event);
            return "processed";
        }
        audit(tenant, message, "ignored", "event_" + event);
        return "ignored";
    }

    private String transfer(TenantContext tenant, WeComAppConfig app,
                            WeComEventParser.Inbound message,
                            WeComIdentityService.BoundIdentity identity, String sessionId) {
        try {
            ChannelRuntimeClient.CreateTicketCommand command =
                    new ChannelRuntimeClient.CreateTicketCommand(
                            identity.member().id(),
                            message.group() ? "wecom_group" : "wecom_dm",
                            "企业微信转人工",
                            "用户在企业微信请求人工处理",
                            "consult", "P2", sessionId,
                            message.group() ? message.chatId() : null,
                            null, message.msgId(), null);
            ChannelRuntimeClient.TicketSnapshot ticket = runtimeClient.createTicket(tenant,
                    identity.member().id(), roles(identity), command);
            if (ticket == null) {
                throw new ChannelRuntimeClient.RuntimeApiException(502, "TICKET_CREATE_FAILED",
                        "工单创建失败");
            }
            String text = messageBuilder.ticketReceipt(ticket.ticketNo(), ticket.title(),
                    ticket.status(), properties.consoleBaseUrl(), ticket.id());
            if (!message.group()) {
                Map<String, Object> card = messageBuilder.ticketCard("工单已创建", ticket.title(),
                        ticket.ticketNo(), ticket.status(), properties.consoleBaseUrl(),
                        ticket.id());
                send(tenant, app, message, "template_card", text, card, "ticket:" + ticket.id());
            } else {
                send(tenant, app, message, "markdown", text, "ticket:" + ticket.id());
            }
            audit(tenant, message, "processed", "ticket_created");
            return "processed";
        } catch (RuntimeException ex) {
            log.warn("企业微信转人工失败 tenant={} msg={}：{}", tenant.tenantId(), message.msgId(),
                    ex.getMessage());
            send(tenant, app, message, "text",
                    "转人工失败，请稍后重试，或直接联系人工客服。", null);
            audit(tenant, message, "failed", "ticket_create_failed");
            return "failed";
        }
    }

    private void send(TenantContext tenant, WeComAppConfig app, WeComEventParser.Inbound message,
                      String format, String content, String notifyKey) {
        send(tenant, app, message, format, content, null, notifyKey);
    }

    private void send(TenantContext tenant, WeComAppConfig app, WeComEventParser.Inbound message,
                      String format, String content, Map<String, Object> card, String notifyKey) {
        String type = message.group() ? WeComApiClient.CHAT_ID : WeComApiClient.TO_USER;
        String receiveId = message.group() ? message.chatId() : message.fromUser();
        if ("template_card".equals(format)) {
            outboundService.enqueueCard(tenant, app, type, receiveId, message.msgId(), card,
                    content, notifyKey);
        } else if ("markdown".equals(format)) {
            outboundService.enqueueMarkdown(tenant, app, type, receiveId, message.msgId(), content,
                    notifyKey);
        } else {
            outboundService.enqueueText(tenant, app, type, receiveId, message.msgId(), content,
                    notifyKey);
        }
    }

    private String notifyKey(WeComEventParser.Inbound message, ChannelRuntimeClient.AskAnswer answer) {
        String base = message.msgId() == null ? String.valueOf(message.createTime())
                : message.msgId();
        String messageId = answer == null || answer.messageId() == null ? "" : answer.messageId();
        return "answer:" + base + ":" + messageId;
    }

    private Set<String> roles(WeComIdentityService.BoundIdentity identity) {
        return identity.member().roles() == null ? Set.of()
                : Set.copyOf(identity.member().roles());
    }

    private void audit(TenantContext tenant, WeComEventParser.Inbound message, String result,
                       String reason) {
        auditClient.record(tenant, message.fromUser(), "channel.message.received",
                "wecom_message", message.msgId() == null ? null : message.msgId(),
                "processed".equals(result) ? "success" : result, reason,
                Map.of("channelType", "wecom", "msgType", String.valueOf(message.msgType()),
                        "group", message.group(),
                        "textLength", message.content() == null ? 0 : message.content().length()));
    }
}

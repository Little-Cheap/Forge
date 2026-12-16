package com.forge.channel.message;

import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.config.ChannelProperties;
import com.forge.channel.feishu.FeishuApiClient;
import com.forge.channel.feishu.FeishuCardBuilder;
import com.forge.channel.feishu.FeishuEventParser;
import com.forge.channel.identity.ChannelIdentityService;
import com.forge.channel.outbound.ChannelOutboundService;
import com.forge.common.tenant.TenantContext;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 飞书入站消息处理：过滤机器人/空消息/未 @ 的群消息，做身份映射与会话映射，
 * 再复用运行时问答，最后以问答卡片回复；未绑定、未授权群只发引导卡，不返回知识。
 */
@Component
public class ChannelInboundHandler {

    private static final Logger log = LoggerFactory.getLogger(ChannelInboundHandler.class);

    private final ChannelIdentityService identityService;
    private final ChannelConversationService conversationService;
    private final ChannelRuntimeClient runtimeClient;
    private final ChannelOutboundService outboundService;
    private final FeishuCardBuilder cardBuilder;
    private final FeishuApiClient feishuApiClient;
    private final ChannelAuditClient auditClient;
    private final ChannelProperties properties;

    public ChannelInboundHandler(ChannelIdentityService identityService,
                                 ChannelConversationService conversationService,
                                 ChannelRuntimeClient runtimeClient,
                                 ChannelOutboundService outboundService,
                                 FeishuCardBuilder cardBuilder, FeishuApiClient feishuApiClient,
                                 ChannelAuditClient auditClient, ChannelProperties properties) {
        this.identityService = identityService;
        this.conversationService = conversationService;
        this.runtimeClient = runtimeClient;
        this.outboundService = outboundService;
        this.cardBuilder = cardBuilder;
        this.feishuApiClient = feishuApiClient;
        this.auditClient = auditClient;
        this.properties = properties;
    }

    public String handle(TenantContext tenant, ChannelAppConfig app, FeishuEventParser.Envelope envelope,
                         FeishuEventParser.InboundMessage message) {
        if (!ChannelRoutingPolicy.senderAllowed(message.senderType())) {
            audit(tenant, message, envelope, "ignored", "sender_not_user");
            return "ignored";
        }
        if (message.group() && !mentionedBot(app, message)) {
            audit(tenant, message, envelope, "ignored", "not_mentioned");
            return "ignored";
        }
        String question = ChannelRoutingPolicy.stripMentions(message.text(), message.mentions());
        if (question.isBlank()) {
            sendSimple(tenant, app, message, "暂不支持该消息类型", "目前只支持文本提问，请直接输入问题。");
            audit(tenant, message, envelope, "ignored", "empty_or_unsupported");
            return "ignored";
        }
        if (message.group()) {
            String status = conversationService.groupStatus(tenant, app, message.chatId());
            if (!"active".equals(status) || !app.groupAllowed(message.chatId())) {
                sendCard(tenant, app, message, cardBuilder.groupUnauthorizedCard(), null);
                audit(tenant, message, envelope, "ignored", "group_unauthorized");
                return "ignored";
            }
        }
        ChannelIdentityService.BoundIdentity identity;
        try {
            identity = identityService.resolve(tenant, app, message);
        } catch (ChannelIdentityService.UnboundIdentityException ex) {
            identityService.recordPendingQuestion(tenant, ex.identityId(), question,
                    message.chatId(), message.group());
            sendCard(tenant, app, message,
                    cardBuilder.bindingCard(ex.reason(), properties.consoleBaseUrl()), null);
            audit(tenant, message, envelope, "ignored", "identity_" + ex.reason());
            return "ignored";
        }
        if (!conversationService.acceptOrder(tenant, app, message.chatId(),
                message.messageId(), message.createTime())) {
            audit(tenant, message, envelope, "dropped", "out_of_order");
            return "dropped_out_of_order";
        }
        String chatName = null;
        if (message.group()) {
            try {
                chatName = feishuApiClient.chatName(app, message.chatId());
            } catch (RuntimeException ex) {
                log.debug("读取飞书群名称失败 chat={}：{}", message.chatId(), ex.getMessage());
            }
        }
        String sessionId;
        try {
            sessionId = conversationService.ensureSession(tenant, app, identity.member(),
                    message.chatId(), message.group(), chatName);
        } catch (RuntimeException ex) {
            log.warn("创建飞书会话失败 tenant={} chat={}：{}", tenant.tenantId(), message.chatId(),
                    ex.getMessage());
            sendSimple(tenant, app, message, "暂时无法开始会话",
                    "会话创建失败，请稍后重试；如持续失败请联系管理员。");
            audit(tenant, message, envelope, "failed", "session_create_failed");
            return "failed";
        }
        try {
            ChannelRuntimeClient.AskAnswer answer = runtimeClient.ask(tenant, identity.member().id(),
                    roles(identity), sessionId, question);
            Map<String, Object> card = cardBuilder.answerCard(answer.answer(), answer.citations(),
                    message.group(), sessionId, answer.messageId(), properties.consoleBaseUrl());
            String fallback = answer.answer() != null && answer.answer().length() > 400
                    ? answer.answer().substring(0, 400) + "…" : answer.answer();
            outboundService.enqueueCard(tenant, app, receiveId(message, false),
                    receiveIdType(message), message.messageId(), card, null, fallback);
            audit(tenant, message, envelope, "processed", null);
            return "processed";
        } catch (ChannelRuntimeClient.RuntimeApiException ex) {
            Map<String, Object> card = cardBuilder.answerCard(
                    ex.getMessage() + "。你可以稍后重试，或点击「转人工」创建工单。",
                    List.of(), message.group(), sessionId, null, properties.consoleBaseUrl());
            outboundService.enqueueCard(tenant, app, receiveId(message, false), receiveIdType(message),
                    message.messageId(), card, null, ex.getMessage());
            audit(tenant, message, envelope, "failed", "runtime_" + ex.code());
            return "failed";
        } catch (RuntimeException ex) {
            log.warn("飞书问答失败 tenant={} message={}：{}", tenant.tenantId(),
                    message.messageId(), ex.getMessage());
            Map<String, Object> card = cardBuilder.answerCard(
                    "问答服务暂不可用，请稍后重试，或点击「转人工」创建工单。",
                    List.of(), message.group(), sessionId, null, properties.consoleBaseUrl());
            outboundService.enqueueCard(tenant, app, receiveId(message, false), receiveIdType(message),
                    message.messageId(), card, null, "问答服务暂不可用，请稍后重试。");
            audit(tenant, message, envelope, "failed", "runtime_error");
            return "failed";
        }
    }

    private boolean mentionedBot(ChannelAppConfig app, FeishuEventParser.InboundMessage message) {
        if (message.mentions() == null || message.mentions().isEmpty()) {
            return false;
        }
        String botOpenId;
        try {
            botOpenId = feishuApiClient.botOpenId(app);
        } catch (RuntimeException ex) {
            log.warn("读取飞书机器人信息失败 app={}：{}", app.appId(), ex.getMessage());
            return false;
        }
        return ChannelRoutingPolicy.mentioned(botOpenId, message.mentions());
    }

    private void sendSimple(TenantContext tenant, ChannelAppConfig app,
                            FeishuEventParser.InboundMessage message, String title, String text) {
        sendCard(tenant, app, message, cardBuilder.simpleCard(title, text, "orange"), null);
    }

    private void sendCard(TenantContext tenant, ChannelAppConfig app,
                          FeishuEventParser.InboundMessage message, Map<String, Object> card,
                          String fallbackText) {
        outboundService.enqueueCard(tenant, app, receiveId(message, false), receiveIdType(message),
                message.messageId(), card, null, fallbackText);
    }

    private String receiveId(FeishuEventParser.InboundMessage message, boolean unused) {
        return message.group() ? message.chatId() : message.senderOpenId();
    }

    private String receiveIdType(FeishuEventParser.InboundMessage message) {
        return message.group() ? "chat_id" : "open_id";
    }

    private java.util.Set<String> roles(ChannelIdentityService.BoundIdentity identity) {
        return identity.member().roles() == null ? java.util.Set.of()
                : java.util.Set.copyOf(identity.member().roles());
    }

    private void audit(TenantContext tenant, FeishuEventParser.InboundMessage message,
                       FeishuEventParser.Envelope envelope, String result, String reason) {
        auditClient.record(tenant, message.senderOpenId(), "channel.message.received",
                "feishu_message", message.messageId(), "processed".equals(result) ? "success" : result,
                reason, Map.of("eventId", envelope.eventId(), "eventType", envelope.eventType(),
                        "group", message.group(), "textLength", questionLength(message)));
    }

    private int questionLength(FeishuEventParser.InboundMessage message) {
        return message.text() == null ? 0 : message.text().length();
    }
}

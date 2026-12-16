package com.forge.channel.message;

import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.feishu.FeishuApiClient;
import com.forge.channel.feishu.FeishuCardBuilder;
import com.forge.channel.feishu.FeishuEventParser;
import com.forge.channel.outbound.ChannelOutboundService;
import com.forge.common.tenant.TenantContext;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 机器人进群/退群：维护群授权状态，进群时发一次接入卡，退群后停止推送。 */
@Component
public class ChannelGroupHandler {

    private static final Logger log = LoggerFactory.getLogger(ChannelGroupHandler.class);

    private final ChannelConversationService conversationService;
    private final FeishuApiClient feishuApiClient;
    private final FeishuCardBuilder cardBuilder;
    private final ChannelOutboundService outboundService;
    private final ChannelAuditClient auditClient;

    public ChannelGroupHandler(ChannelConversationService conversationService,
                               FeishuApiClient feishuApiClient, FeishuCardBuilder cardBuilder,
                               ChannelOutboundService outboundService,
                               ChannelAuditClient auditClient) {
        this.conversationService = conversationService;
        this.feishuApiClient = feishuApiClient;
        this.cardBuilder = cardBuilder;
        this.outboundService = outboundService;
        this.auditClient = auditClient;
    }

    public String handle(TenantContext tenant, ChannelAppConfig app,
                         FeishuEventParser.Envelope envelope, boolean added) {
        FeishuEventParser.BotEvent event = null;
        try {
            event = new FeishuEventParser.BotEvent(
                    envelope.event().path("chat_id").asText(null),
                    envelope.event().path("operator_id").path("open_id").asText(null),
                    envelope.event().path("operator_id").path("user_id").asText(null),
                    envelope.event().path("operator_id").path("union_id").asText(null));
        } catch (RuntimeException ex) {
            log.warn("解析飞书群事件失败 event={}：{}", envelope.eventId(), ex.getMessage());
        }
        if (event == null || event.chatId() == null || event.chatId().isBlank()) {
            auditClient.record(tenant, "system", "channel.group.event", "feishu_event",
                    envelope.eventId(), "error", "missing_chat_id", Map.of());
            return "ignored";
        }
        String chatName = null;
        try {
            chatName = feishuApiClient.chatName(app, event.chatId());
        } catch (RuntimeException ex) {
            log.debug("读取飞书群名称失败 chat={}：{}", event.chatId(), ex.getMessage());
        }
        conversationService.ensureGroup(tenant, app, event.chatId(), chatName, added);
        auditClient.record(tenant, event.operatorOpenId(),
                added ? "channel.group.added" : "channel.group.removed",
                "channel_group", event.chatId(),
                Map.of("eventId", envelope.eventId(), "chatName", chatName == null ? "" : chatName));
        if (added) {
            Map<String, Object> card = cardBuilder.simpleCard("Forge 助手已接入本群",
                    "在群里 @我 提问即可获得带引用的答案，也可以点击「转人工」创建工单。\n"
                            + (app.groupAuthRequired()
                                    ? "本群需要管理员在控制台确认授权后才会回答。"
                                    : "本群已自动授权，现在可以开始提问。"),
                    "green");
            outboundService.enqueueCard(tenant, app, event.chatId(), "chat_id", null, card,
                    "group:added:" + event.chatId() + ":" + envelope.eventId(),
                    "Forge 助手已接入本群，@我 提问即可。");
        }
        return "processed";
    }
}

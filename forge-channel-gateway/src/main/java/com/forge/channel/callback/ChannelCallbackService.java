package com.forge.channel.callback;

import com.fasterxml.jackson.databind.JsonNode;
import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.app.ChannelAppService;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.card.CardActionHandler;
import com.forge.channel.event.ChannelEventService;
import com.forge.channel.feishu.FeishuCrypto;
import com.forge.channel.feishu.FeishuEventParser;
import com.forge.channel.feishu.FeishuSignatureVerifier;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 飞书回调编排：解析 → 验签/解密 → URL 校验 → 幂等落库 → 3 秒内 ACK → 异步处理。
 * 签名失败 401，解密失败 400，渠道禁用 403，配置不完整 503，全部不进入业务。
 */
@Service
public class ChannelCallbackService {

    private static final Logger log = LoggerFactory.getLogger(ChannelCallbackService.class);

    private final ChannelAppService appService;
    private final FeishuEventParser parser;
    private final FeishuSignatureVerifier signatureVerifier;
    private final ChannelEventService eventService;
    private final CardActionHandler cardActionHandler;
    private final ChannelAuditClient auditClient;

    public ChannelCallbackService(ChannelAppService appService, FeishuEventParser parser,
                                  FeishuSignatureVerifier signatureVerifier,
                                  ChannelEventService eventService,
                                  CardActionHandler cardActionHandler,
                                  ChannelAuditClient auditClient) {
        this.appService = appService;
        this.parser = parser;
        this.signatureVerifier = signatureVerifier;
        this.eventService = eventService;
        this.cardActionHandler = cardActionHandler;
        this.auditClient = auditClient;
    }

    public Object receive(UUID tenantId, String accountKey, HttpHeaders headers, String rawBody) {
        TenantContext systemTenant = new TenantContext(tenantId, null, null, Set.of(), Set.of(),
                IsolationLevel.L0, null);
        ChannelAppConfig app = appService.find(systemTenant, accountKey)
                .orElseThrow(() -> ForgeException.notFound(ErrorCodes.CHANNEL_APP_NOT_FOUND,
                        "渠道应用不存在"));
        if (!app.enabled()) {
            throw new ForgeException(ErrorCodes.CHANNEL_APP_DISABLED, HttpStatus.FORBIDDEN,
                    "渠道应用已停用");
        }
        if (!app.ready()) {
            throw new ForgeException(ErrorCodes.CHANNEL_CONFIG_INCOMPLETE,
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "飞书应用凭据未配置完整（App ID/Secret、Encrypt Key、Verification Token）");
        }

        JsonNode root = parser.readTree(rawBody);
        String nonce = null;
        if (root.hasNonNull("encrypt")) {
            if (!notBlank(app.encryptKey())) {
                throw new ForgeException(ErrorCodes.CHANNEL_CONFIG_INCOMPLETE,
                        HttpStatus.SERVICE_UNAVAILABLE, "飞书 Encrypt Key 未配置，无法解密回调");
            }
            try {
                root = parser.readTree(FeishuCrypto.decrypt(root.get("encrypt").asText(),
                        app.encryptKey()));
            } catch (FeishuCrypto.FeishuProtocolException ex) {
                auditClient.record(systemTenant, "system", "channel.callback.rejected",
                        "feishu_event", null, "error", "DECRYPT_FAILED", Map.of());
                throw new ForgeException(ErrorCodes.CHANNEL_DECRYPT_FAILED, HttpStatus.BAD_REQUEST,
                        "飞书回调解密失败");
            }
        }

        if ("url_verification".equals(root.path("type").asText())) {
            return urlVerification(tenantId, systemTenant, app, headers, rawBody, root);
        }

        if (notBlank(app.encryptKey())) {
            nonce = signatureVerifier.verify(headers, rawBody, app.encryptKey());
        } else {
            String token = root.path("header").path("token").asText(null);
            if (token == null) {
                token = root.path("token").asText(null);
            }
            if (!notBlank(app.verificationToken()) || !FeishuCrypto.constantTimeEquals(
                    app.verificationToken(), token)) {
                throw new ForgeException(ErrorCodes.CHANNEL_SIGNATURE_INVALID, HttpStatus.UNAUTHORIZED,
                        "飞书回调 Verification Token 不匹配");
            }
        }
        FeishuEventParser.Envelope envelope = parser.envelope(root);
        if (nonce != null && !eventService.claimDedupe(tenantId, app.id(),
                FeishuDedupeKeys.nonce(nonce), 600)) {
            auditClient.record(systemTenant, "system", "channel.callback.rejected", "feishu_event",
                    envelope.eventId(), "error", "NONCE_REPLAY", Map.of());
            return ack();
        }

        if ("card.action.trigger".equals(envelope.eventType())) {
            return cardAction(tenantId, systemTenant, app, envelope, root);
        }

        String messageId = null;
        String chatId = null;
        String openId = null;
        if ("im.message.receive_v1".equals(envelope.eventType())) {
            FeishuEventParser.InboundMessage message = parser.message(envelope.event());
            messageId = message.messageId();
            chatId = message.chatId();
            openId = message.senderOpenId();
        } else if (envelope.eventType().startsWith("im.chat.member.bot.")) {
            chatId = envelope.event().path("chat_id").asText(null);
            openId = envelope.event().path("operator_id").path("open_id").asText(null);
        }
        UUID eventId = eventService.register(tenantId, app, envelope, messageId, chatId, openId, root);
        if (eventId == null) {
            auditClient.record(systemTenant, openId, "channel.callback.duplicate", "feishu_event",
                    envelope.eventId(), "success", null, Map.of("eventType", envelope.eventType()));
            return ack();
        }
        appService.markEvent(tenantId);
        eventService.schedule(tenantId, eventId);
        return ack();
    }

    private Object urlVerification(UUID tenantId, TenantContext tenant, ChannelAppConfig app,
                                   HttpHeaders headers, String rawBody, JsonNode root) {
        if (headers.getFirst(FeishuSignatureVerifier.HEADER_SIGNATURE) != null
                && notBlank(app.encryptKey())) {
            signatureVerifier.verify(headers, rawBody, app.encryptKey());
        }
        FeishuEventParser.UrlVerification verification = parser.urlVerification(root);
        if (!notBlank(app.verificationToken())
                || !FeishuCrypto.constantTimeEquals(app.verificationToken(), verification.token())) {
            throw new ForgeException(ErrorCodes.CHANNEL_SIGNATURE_INVALID, HttpStatus.UNAUTHORIZED,
                    "飞书 URL 校验 Token 不匹配");
        }
        appService.markVerified(tenantId);
        auditClient.record(tenant, "system", "channel.url.verify", "channel_account",
                app.id().toString(), Map.of("result", "success"));
        return Map.of("challenge", verification.challenge());
    }

    private Object cardAction(UUID tenantId, TenantContext tenant, ChannelAppConfig app,
                              FeishuEventParser.Envelope envelope, JsonNode root) {
        FeishuEventParser.CardAction action = parser.cardAction(envelope);
        String dedupeKey = FeishuDedupeKeys.action(action);
        UUID eventId = eventService.register(tenantId, app, envelope, null, action.chatId(),
                action.openId(), root);
        if (eventId == null) {
            return toast("info", "该操作已处理");
        }
        appService.markEvent(tenantId);
        if (!eventService.claimDedupe(tenantId, app.id(), dedupeKey, 30)) {
            eventService.mark(tenantId, eventId, "duplicate", "double_click");
            return toast("info", "已处理，请勿重复点击");
        }
        CardActionHandler.CardResponse response = cardActionHandler.handle(tenant, app, action,
                envelope.eventId());
        eventService.mark(tenantId, eventId, "error".equals(response.toastType()) ? "failed" : "processed",
                "error".equals(response.toastType()) ? response.toastContent() : null);
        return cardResponse(response);
    }

    private Map<String, Object> cardResponse(CardActionHandler.CardResponse response) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("toast", Map.of("type", response.toastType(), "content", response.toastContent()));
        if (response.card() != null) {
            body.put("card", Map.of("type", "raw", "data", response.card()));
        }
        return body;
    }

    private Map<String, Object> toast(String type, String content) {
        return Map.of("toast", Map.of("type", type, "content", content));
    }

    private Map<String, Object> ack() {
        return Map.of("code", 0, "msg", "success");
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}

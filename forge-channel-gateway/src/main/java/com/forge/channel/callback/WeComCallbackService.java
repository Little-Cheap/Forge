package com.forge.channel.callback;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.app.WeComAppConfig;
import com.forge.channel.app.WeComAppService;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.event.WeComEventService;
import com.forge.channel.wecom.WeComCrypto;
import com.forge.channel.wecom.WeComEventParser;
import com.forge.channel.wecom.WeComSignatureVerifier;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 企业微信回调编排：校验签名 → 解密 → 校验 receiveid → 幂等落库 → 立即 ACK → 异步处理。
 *
 * <p>签名失败 401；解密失败或报文非法 400；渠道停用 403；配置不完整 503，均不进入业务。
 * GET 用于配置回调 URL 时的 echostr 校验，返回解密后的明文。
 */
@Service
public class WeComCallbackService {

    private static final Logger log = LoggerFactory.getLogger(WeComCallbackService.class);

    private final WeComAppService appService;
    private final WeComSignatureVerifier signatureVerifier;
    private final WeComEventParser parser;
    private final WeComEventService eventService;
    private final ChannelAuditClient auditClient;
    private final ObjectMapper objectMapper;

    public WeComCallbackService(WeComAppService appService,
                                WeComSignatureVerifier signatureVerifier,
                                WeComEventParser parser, WeComEventService eventService,
                                ChannelAuditClient auditClient, ObjectMapper objectMapper) {
        this.appService = appService;
        this.signatureVerifier = signatureVerifier;
        this.parser = parser;
        this.eventService = eventService;
        this.auditClient = auditClient;
        this.objectMapper = objectMapper;
    }

    /** GET 回调地址校验：验签 + 解密 echostr，返回明文。 */
    public String verifyUrl(UUID tenantId, String accountKey, String signature, String timestamp,
                            String nonce, String echostr) {
        TenantContext tenant = systemTenant(tenantId);
        WeComAppConfig app = requireApp(tenant, accountKey);
        if (!app.ready()) {
            throw new ForgeException(ErrorCodes.CHANNEL_CONFIG_INCOMPLETE,
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "企业微信应用凭据未配置完整（CorpID / AgentId / Secret / Token / EncodingAESKey）");
        }
        signatureVerifier.verify(app.token(), timestamp, nonce, echostr, signature);
        String plain;
        try {
            plain = WeComCrypto.decrypt(echostr, app.encodingAesKey(), app.corpId());
        } catch (WeComCrypto.WeComReceiveIdMismatchException ex) {
            auditClient.record(tenant, "system", "channel.url.verify", "channel_account",
                    app.id().toString(), "denied", "RECEIVE_ID_MISMATCH", Map.of());
            throw new ForgeException(ErrorCodes.CHANNEL_SIGNATURE_INVALID, HttpStatus.UNAUTHORIZED,
                    "企业微信回调 receiveid 校验失败");
        } catch (WeComCrypto.WeComProtocolException ex) {
            auditClient.record(tenant, "system", "channel.url.verify", "channel_account",
                    app.id().toString(), "error", "DECRYPT_FAILED", Map.of());
            throw new ForgeException(ErrorCodes.CHANNEL_DECRYPT_FAILED, HttpStatus.BAD_REQUEST,
                    "企业微信 echostr 解密失败");
        }
        appService.markVerified(tenantId);
        auditClient.record(tenant, "system", "channel.url.verify", "channel_account",
                app.id().toString(), Map.of("result", "success"));
        return plain;
    }

    /** POST 消息/事件回调：落库后立即返回，业务处理异步执行。 */
    public void receive(UUID tenantId, String accountKey, String signature, String timestamp,
                        String nonce, String rawBody) {
        TenantContext tenant = systemTenant(tenantId);
        WeComAppConfig app = requireApp(tenant, accountKey);
        if (!app.enabled()) {
            throw new ForgeException(ErrorCodes.CHANNEL_APP_DISABLED, HttpStatus.FORBIDDEN,
                    "渠道应用已停用");
        }
        if (!app.ready()) {
            throw new ForgeException(ErrorCodes.CHANNEL_CONFIG_INCOMPLETE,
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "企业微信应用凭据未配置完整（CorpID / AgentId / Secret / Token / EncodingAESKey）");
        }
        WeComEventParser.Outer outer = parser.outer(rawBody);
        signatureVerifier.verify(app.token(), timestamp, nonce, outer.encrypted(), signature);

        if (!eventService.claimDedupe(tenantId, app.id(), "nonce:" + nonce, 600)) {
            auditClient.record(tenant, "system", "channel.callback.rejected", "wecom_event",
                    null, "error", "NONCE_REPLAY", Map.of());
            return;
        }
        String innerXml;
        try {
            innerXml = WeComCrypto.decrypt(outer.encrypted(), app.encodingAesKey(), app.corpId());
        } catch (WeComCrypto.WeComReceiveIdMismatchException ex) {
            auditClient.record(tenant, "system", "channel.callback.rejected", "wecom_event",
                    null, "error", "RECEIVE_ID_MISMATCH", Map.of());
            throw new ForgeException(ErrorCodes.CHANNEL_SIGNATURE_INVALID, HttpStatus.UNAUTHORIZED,
                    "企业微信回调 receiveid 校验失败");
        } catch (WeComCrypto.WeComProtocolException ex) {
            auditClient.record(tenant, "system", "channel.callback.rejected", "wecom_event",
                    null, "error", "DECRYPT_FAILED", Map.of());
            throw new ForgeException(ErrorCodes.CHANNEL_DECRYPT_FAILED, HttpStatus.BAD_REQUEST,
                    "企业微信回调解密失败");
        }
        WeComEventParser.Inbound message = parser.inbound(innerXml);
        String eventType = parser.isEvent(message) ? "event:" + String.valueOf(message.event())
                : String.valueOf(message.msgType());
        String conversationId = message.group() ? message.chatId() : message.fromUser();
        String payload = writePayload(innerXml);
        UUID eventId = eventService.register(tenantId, app, parser.dedupeKey(message), eventType,
                message.msgType(), message.msgId(), conversationId, message.fromUser(), payload);
        if (eventId == null) {
            auditClient.record(tenant, message.fromUser(), "channel.callback.duplicate",
                    "wecom_event", message.msgId(), "success", null,
                    Map.of("msgType", String.valueOf(message.msgType())));
            return;
        }
        appService.markEvent(tenantId);
        eventService.schedule(tenantId, eventId);
        log.debug("企业微信回调已受理 tenant={} event={} type={}", tenantId, eventId, eventType);
    }

    private WeComAppConfig requireApp(TenantContext tenant, String accountKey) {
        return appService.find(tenant, accountKey)
                .orElseThrow(() -> ForgeException.notFound(ErrorCodes.CHANNEL_APP_NOT_FOUND,
                        "渠道应用不存在"));
    }

    private String writePayload(String innerXml) {
        try {
            return objectMapper.writeValueAsString(Map.of("xml", innerXml));
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "回调报文落库序列化失败", ex);
        }
    }

    private TenantContext systemTenant(UUID tenantId) {
        return new TenantContext(tenantId, null, null, Set.of(), Set.of(), IsolationLevel.L0, null);
    }
}

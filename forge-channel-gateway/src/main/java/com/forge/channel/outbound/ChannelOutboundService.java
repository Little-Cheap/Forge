package com.forge.channel.outbound;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.app.ChannelAppService;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.config.ChannelProperties;
import com.forge.channel.db.ChannelJdbc;
import com.forge.channel.feishu.FeishuApiClient;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 出站消息：先落 ch.outbound_message 再发送，失败按 1s/5s/30s 退避重试，最多 N 次后置 dead。
 * notify_key 唯一约束保证同一工单事件不会重复发卡。当前为进程内异步重试，
 * 进程重启后未发送的消息保留为 pending，需后续 Outbox Worker 托管。
 */
@Service
public class ChannelOutboundService {

    private static final Logger log = LoggerFactory.getLogger(ChannelOutboundService.class);

    private final ChannelJdbc channelJdbc;
    private final ChannelAppService appService;
    private final FeishuApiClient feishuApiClient;
    private final ChannelProperties properties;
    private final ChannelAuditClient auditClient;
    private final ObjectMapper objectMapper;

    public ChannelOutboundService(ChannelJdbc channelJdbc, ChannelAppService appService,
                                  FeishuApiClient feishuApiClient, ChannelProperties properties,
                                  ChannelAuditClient auditClient, ObjectMapper objectMapper) {
        this.channelJdbc = channelJdbc;
        this.appService = appService;
        this.feishuApiClient = feishuApiClient;
        this.properties = properties;
        this.auditClient = auditClient;
        this.objectMapper = objectMapper;
    }

    public boolean enqueueCard(TenantContext tenant, ChannelAppConfig app, String receiveId,
                               String receiveIdType, String replyTo, Map<String, Object> card,
                               String notifyKey, String fallbackText) {
        return enqueue(tenant, app, receiveId, receiveIdType, replyTo, "interactive", card,
                fallbackText, notifyKey);
    }

    public boolean enqueueText(TenantContext tenant, ChannelAppConfig app, String receiveId,
                               String receiveIdType, String replyTo, String text, String notifyKey) {
        return enqueue(tenant, app, receiveId, receiveIdType, replyTo, "text", null, text, notifyKey);
    }

    private boolean enqueue(TenantContext tenant, ChannelAppConfig app, String receiveId,
                            String receiveIdType, String replyTo, String msgType,
                            Map<String, Object> card, String text, String notifyKey) {
        UUID id = Uuid7.generate();
        String cardJson = card == null ? null : writeJson(card);
        int inserted = channelJdbc.write(tenant, jdbc -> jdbc.update("""
                INSERT INTO ch.outbound_message
                    (id, tenant_id, channel_account_id, channel_app_id, external_conversation_id,
                     reply_to, status, retry_count, next_retry_at, created_at, receive_id,
                     receive_id_type, msg_type, card, text_content, notify_key)
                VALUES (?, ?, ?, ?, ?, ?, 'pending', 0, now(), now(), ?, ?, ?, ?::jsonb, ?, ?)
                ON CONFLICT (tenant_id, channel_app_id, notify_key) WHERE notify_key IS NOT NULL
                DO NOTHING
                """, id, tenant.tenantId(), app.id(), app.id(), receiveId, replyTo, receiveId,
                receiveIdType, msgType, cardJson, text, notifyKey));
        if (inserted == 0) {
            return false;
        }
        Mono.fromRunnable(() -> sendWithRetry(tenant.tenantId(), id))
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe();
        return true;
    }

    private void sendWithRetry(UUID tenantId, UUID outboundId) {
        TenantContext tenant = new TenantContext(tenantId, null, null, Set.of(), Set.of(),
                IsolationLevel.L0, null);
        for (int attempt = 1; attempt <= properties.outboundMaxAttempts(); attempt += 1) {
            OutboundRow row = load(tenant, outboundId).orElse(null);
            if (row == null || "sent".equals(row.status()) || "dead".equals(row.status())) {
                return;
            }
            ChannelAppConfig app = appService.findById(tenant, row.appId()).orElse(null);
            if (app == null || !app.hasCredentials()) {
                markDead(tenant, row, "渠道应用未配置 App ID / App Secret");
                return;
            }
            try {
                String providerMessageId = "interactive".equals(row.msgType())
                        ? feishuApiClient.sendCard(app, row.receiveId(), row.receiveIdType(),
                                readCard(row.card()))
                        : feishuApiClient.sendText(app, row.receiveId(), row.receiveIdType(),
                                row.text());
                markSent(tenant, row, providerMessageId);
                return;
            } catch (RuntimeException ex) {
                boolean last = attempt >= properties.outboundMaxAttempts();
                markFailed(tenant, row, ex.getMessage(), last);
                if (last) {
                    auditFailure(tenant, row, ex.getMessage());
                    log.warn("渠道出站消息最终失败 outbound={} receive={}：{}", row.id(),
                            row.receiveId(), ex.getMessage());
                    if ("interactive".equals(row.msgType()) && row.text() != null
                            && !row.text().isBlank()) {
                        enqueueText(tenant, app, row.receiveId(), row.receiveIdType(), null,
                                row.text(), row.notifyKey() == null ? null : row.notifyKey() + ":text");
                    }
                    return;
                }
                sleep(attempt == 1 ? 1000L : attempt == 2 ? 5000L : 30000L);
            }
        }
    }

    private void markSent(TenantContext tenant, OutboundRow row, String providerMessageId) {
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.outbound_message
                   SET status = 'sent', external_message_id = ?, sent_at = now(), error = NULL
                 WHERE tenant_id = ? AND id = ?
                """, providerMessageId, tenant.tenantId(), row.id()));
    }

    private void markFailed(TenantContext tenant, OutboundRow row, String error, boolean last) {
        int retry = row.retryCount() + 1;
        String status = last ? "dead" : "failed";
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.outbound_message
                   SET status = ?, retry_count = ?, error = ?,
                       next_retry_at = now() + make_interval(secs => ?)
                 WHERE tenant_id = ? AND id = ?
                """, status, retry, truncate(error), retry * 5.0, tenant.tenantId(), row.id()));
    }

    private void markDead(TenantContext tenant, OutboundRow row, String error) {
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.outbound_message SET status = 'dead', error = ?
                 WHERE tenant_id = ? AND id = ?
                """, truncate(error), tenant.tenantId(), row.id()));
        auditFailure(tenant, row, error);
    }

    private void auditFailure(TenantContext tenant, OutboundRow row, String error) {
        auditClient.record(tenant, "system", "channel.message.send_failed", "outbound_message",
                row.id().toString(), "error", truncate(error),
                Map.of("msgType", String.valueOf(row.msgType()), "retryCount", row.retryCount()));
    }

    private Optional<OutboundRow> load(TenantContext tenant, UUID id) {
        return channelJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id, tenant_id, channel_app_id, receive_id, receive_id_type, msg_type,
                               card::text AS card, text_content, notify_key, status, retry_count
                          FROM ch.outbound_message
                         WHERE tenant_id = ? AND id = ?
                        """, (rs, rowNum) -> new OutboundRow(
                        rs.getObject("id", UUID.class), rs.getObject("channel_app_id", UUID.class),
                        rs.getString("receive_id"), rs.getString("receive_id_type"),
                        rs.getString("msg_type"), rs.getString("card"), rs.getString("text_content"),
                        rs.getString("notify_key"), rs.getString("status"), rs.getInt("retry_count")),
                tenant.tenantId(), id)).stream().findFirst();
    }

    private Map<String, Object> readCard(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception ex) {
            throw new IllegalStateException("出站卡片解析失败", ex);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("出站卡片序列化失败", ex);
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private record OutboundRow(UUID id, UUID appId, String receiveId, String receiveIdType,
                               String msgType, String card, String text, String notifyKey,
                               String status, int retryCount) {
    }
}

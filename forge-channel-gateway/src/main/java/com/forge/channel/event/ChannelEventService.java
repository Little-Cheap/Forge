package com.forge.channel.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.app.ChannelAppService;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.db.ChannelJdbc;
import com.forge.channel.feishu.FeishuEventParser;
import com.forge.channel.message.ChannelGroupHandler;
import com.forge.channel.message.ChannelInboundHandler;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 回调事件落库、幂等与异步处理。
 *
 * <p>控制器只做验签/解密/落库与 ACK；消息处理在 boundedElastic 异步执行，
 * 保证 3 秒内返回。event_id 与 external_message_id 双唯一，重复事件直接 ACK。
 */
@Service
public class ChannelEventService {

    private static final Logger log = LoggerFactory.getLogger(ChannelEventService.class);

    private final ChannelJdbc channelJdbc;
    private final ObjectMapper objectMapper;
    private final FeishuEventParser parser;
    private final ChannelAppService appService;
    private final ChannelInboundHandler inboundHandler;
    private final ChannelGroupHandler groupHandler;
    private final ChannelAuditClient auditClient;

    public ChannelEventService(ChannelJdbc channelJdbc, ObjectMapper objectMapper,
                               FeishuEventParser parser, ChannelAppService appService,
                               ChannelInboundHandler inboundHandler, ChannelGroupHandler groupHandler,
                               ChannelAuditClient auditClient) {
        this.channelJdbc = channelJdbc;
        this.objectMapper = objectMapper;
        this.parser = parser;
        this.appService = appService;
        this.inboundHandler = inboundHandler;
        this.groupHandler = groupHandler;
        this.auditClient = auditClient;
    }

    /**
     * 落库事件；返回 null 表示重复（event_id 或 external_message_id 已存在），调用方直接 ACK。
     */
    public UUID register(UUID tenantId, ChannelAppConfig app, FeishuEventParser.Envelope envelope,
                         String externalMessageId, String chatId, String openId,
                         JsonNode payload) {
        TenantContext tenant = systemTenant(tenantId);
        UUID id = Uuid7.generate();
        try {
            int inserted = channelJdbc.write(tenant, jdbc -> jdbc.update("""
                    INSERT INTO ch.feishu_event
                        (id, tenant_id, channel_app_id, event_id, event_type, external_message_id,
                         external_conversation_id, external_user_id, status, payload, received_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'received', ?::jsonb, now())
                    ON CONFLICT (tenant_id, channel_app_id, event_id) DO NOTHING
                    """, id, tenantId, app.id(), envelope.eventId(), envelope.eventType(),
                    externalMessageId, chatId, openId, payload.toString()));
            return inserted == 0 ? null : id;
        } catch (DuplicateKeyException ex) {
            return null;
        }
    }

    public void schedule(UUID tenantId, UUID eventId) {
        Mono.fromRunnable(() -> process(tenantId, eventId))
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe();
    }

    public void mark(UUID tenantId, UUID eventId, String status, String error) {
        TenantContext tenant = systemTenant(tenantId);
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.feishu_event
                   SET status = ?, error = ?, processed_at = now()
                 WHERE tenant_id = ? AND id = ?
                """, status, truncate(error), tenantId, eventId));
    }

    public boolean claimDedupe(UUID tenantId, UUID appId, String key, int ttlSeconds) {
        if (key == null || key.isBlank()) {
            return true;
        }
        TenantContext tenant = systemTenant(tenantId);
        try {
            return channelJdbc.write(tenant, jdbc -> jdbc.update("""
                    INSERT INTO ch.callback_dedupe
                        (tenant_id, channel_app_id, dedupe_key, expires_at, created_at)
                    VALUES (?, ?, ?, now() + make_interval(secs => ?), now())
                    ON CONFLICT (tenant_id, channel_app_id, dedupe_key) DO NOTHING
                    """, tenantId, appId, key, (double) ttlSeconds)) > 0;
        } catch (RuntimeException ex) {
            log.warn("回调去重写入失败，按未重复处理 key={}：{}", key, ex.getMessage());
            return true;
        }
    }

    public Optional<EventRow> load(UUID tenantId, UUID eventId) {
        return channelJdbc.read(systemTenant(tenantId), jdbc -> jdbc.query("""
                        SELECT id, channel_app_id, event_id, event_type, status, payload::text AS payload
                          FROM ch.feishu_event
                         WHERE tenant_id = ? AND id = ?
                        """, (rs, rowNum) -> map(rs), tenantId, eventId))
                .stream().findFirst();
    }

    private void process(UUID tenantId, UUID eventId) {
        TenantContext tenant = systemTenant(tenantId);
        EventRow row = load(tenantId, eventId).orElse(null);
        if (row == null || !"received".equals(row.status())) {
            return;
        }
        mark(tenantId, eventId, "processing", null);
        try {
            ChannelAppConfig app = appService.findById(tenant, row.appId()).orElse(null);
            if (app == null || !app.enabled()) {
                mark(tenantId, eventId, "ignored", "channel_disabled");
                return;
            }
            JsonNode root = objectMapper.readTree(row.payload());
            FeishuEventParser.Envelope envelope = parser.envelope(root);
            String status;
            if ("im.message.receive_v1".equals(envelope.eventType())) {
                FeishuEventParser.InboundMessage message = parser.message(envelope.event());
                status = inboundHandler.handle(tenant, app, envelope, message);
            } else if ("im.chat.member.bot.added_v1".equals(envelope.eventType())) {
                status = groupHandler.handle(tenant, app, envelope, true);
            } else if ("im.chat.member.bot.deleted_v1".equals(envelope.eventType())) {
                status = groupHandler.handle(tenant, app, envelope, false);
            } else {
                status = "ignored";
            }
            mark(tenantId, eventId, status, null);
            auditClient.record(tenant, "system", "channel.event.processed", "feishu_event",
                    envelope.eventId(), Map.of("eventType", envelope.eventType(), "status", status));
        } catch (Exception ex) {
            log.warn("飞书事件处理失败 event={}：{}", eventId, ex.getMessage(), ex);
            mark(tenantId, eventId, "failed", ex.getMessage());
            auditClient.record(tenant, "system", "channel.event.processed", "feishu_event",
                    eventId.toString(), "error", truncate(ex.getMessage()), Map.of());
        }
    }

    private EventRow map(ResultSet rs) throws SQLException {
        return new EventRow(rs.getObject("id", UUID.class), rs.getObject("channel_app_id", UUID.class),
                rs.getString("event_id"), rs.getString("event_type"), rs.getString("status"),
                rs.getString("payload"));
    }

    private TenantContext systemTenant(UUID tenantId) {
        return new TenantContext(tenantId, null, null, Set.of(), Set.of(), IsolationLevel.L0, null);
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }

    public record EventRow(UUID id, UUID appId, String eventId, String eventType, String status,
                           String payload) {
    }
}

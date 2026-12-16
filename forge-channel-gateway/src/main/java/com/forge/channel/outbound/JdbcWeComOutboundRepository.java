package com.forge.channel.outbound;

import com.forge.channel.db.ChannelJdbc;
import com.forge.common.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * 企业微信出站消息的 JDBC 实现，写 ch.outbound_message（渠道基线表）。
 * 与飞书共用出站表，msg_type 区分 text / markdown / template_card。
 */
@Repository
public class JdbcWeComOutboundRepository implements WeComOutboundRepository {

    private final ChannelJdbc channelJdbc;

    public JdbcWeComOutboundRepository(ChannelJdbc channelJdbc) {
        this.channelJdbc = channelJdbc;
    }

    @Override
    public boolean insert(WeComOutboundMessage message) {
        TenantContext tenant = tenant(message.tenantId());
        int inserted = channelJdbc.write(tenant, jdbc -> jdbc.update("""
                INSERT INTO ch.outbound_message
                    (id, tenant_id, channel_account_id, channel_app_id, external_conversation_id,
                     reply_to, status, retry_count, next_retry_at, created_at, receive_id,
                     receive_id_type, msg_type, card, text_content, notify_key)
                VALUES (?, ?, ?, ?, ?, ?, 'pending', 0, now(), now(), ?, ?, ?, ?::jsonb, ?, ?)
                ON CONFLICT (tenant_id, channel_app_id, notify_key) WHERE notify_key IS NOT NULL
                DO NOTHING
                """, message.id(), message.tenantId(), message.appId(), message.appId(),
                message.receiveId(), message.replyTo(), message.receiveId(), message.receiveIdType(),
                message.msgType(), message.cardJson(), message.content(), message.notifyKey()));
        return inserted > 0;
    }

    @Override
    public Optional<WeComOutboundMessage> load(UUID tenantId, UUID outboundId) {
        TenantContext tenant = tenant(tenantId);
        return channelJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id, tenant_id, channel_app_id, receive_id, receive_id_type, msg_type,
                               card::text AS card, text_content, notify_key, status, retry_count
                          FROM ch.outbound_message
                         WHERE tenant_id = ? AND id = ?
                        """, (rs, rowNum) -> map(rs), tenantId, outboundId))
                .stream().findFirst();
    }

    @Override
    public void markSending(UUID tenantId, UUID outboundId) {
        TenantContext tenant = tenant(tenantId);
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.outbound_message SET status = 'sending'
                 WHERE tenant_id = ? AND id = ? AND status IN ('pending', 'failed')
                """, tenantId, outboundId));
    }

    @Override
    public void markSent(UUID tenantId, UUID outboundId, String providerMessageId) {
        TenantContext tenant = tenant(tenantId);
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.outbound_message
                   SET status = 'sent', external_message_id = ?, sent_at = now(), error = NULL
                 WHERE tenant_id = ? AND id = ?
                """, providerMessageId, tenantId, outboundId));
    }

    @Override
    public void markFailed(UUID tenantId, UUID outboundId, int retryCount, String error,
                           double nextRetrySeconds, boolean terminal) {
        TenantContext tenant = tenant(tenantId);
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.outbound_message
                   SET status = ?, retry_count = ?, error = ?,
                       next_retry_at = now() + make_interval(secs => ?)
                 WHERE tenant_id = ? AND id = ?
                """, terminal ? "dead" : "failed", retryCount, truncate(error), nextRetrySeconds,
                tenantId, outboundId));
    }

    private WeComOutboundMessage map(ResultSet rs) throws SQLException {
        return new WeComOutboundMessage(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getObject("channel_app_id", UUID.class),
                rs.getString("receive_id_type"),
                rs.getString("receive_id"),
                null,
                rs.getString("msg_type"),
                rs.getString("text_content"),
                rs.getString("card"),
                rs.getString("notify_key"),
                rs.getString("status"),
                rs.getInt("retry_count"));
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }

    private TenantContext tenant(UUID tenantId) {
        return new TenantContext(tenantId, null, null, Set.of(), Set.of(),
                com.forge.common.tenant.IsolationLevel.L0, null);
    }
}

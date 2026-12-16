package com.forge.channel.message;

import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.db.ChannelJdbc;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.identity.ChannelMemberView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 会话映射与乱序保护。会话键：租户 + 应用 + 会话类型 + 外部会话 ID + agentKey。
 * 群聊按群共享绑定，但运行时会话仍按成员隔离，避免群成员以他人身份读取个人会话。
 */
@Service
public class ChannelConversationService {

    private static final String SELECT = """
            SELECT id, session_id, status, external_name, last_message_at
              FROM ch.conversation_binding
             WHERE tenant_id = ? AND channel_account_id = ?
               AND external_conversation_id = ? AND agent_key = ?
            """;

    private final ChannelJdbc channelJdbc;
    private final ChannelRuntimeClient runtimeClient;

    public ChannelConversationService(ChannelJdbc channelJdbc, ChannelRuntimeClient runtimeClient) {
        this.channelJdbc = channelJdbc;
        this.runtimeClient = runtimeClient;
    }

    public String ensureSession(TenantContext tenant, ChannelAppConfig app, ChannelMemberView member,
                                String chatId, boolean group, String chatName) {
        return ensureSession(tenant, app.id(), app.agentKey(), app.groupAuthRequired(), member,
                chatId, group, chatName, "feishu");
    }

    /**
     * 渠道无关的会话映射：飞书与企业微信都走这里，channel 只影响运行时会话标记与标题。
     * 群聊按群共享绑定，但会话仍按成员隔离。
     */
    public String ensureSession(TenantContext tenant, UUID appId, String agentKey,
                                boolean groupAuthRequired, ChannelMemberView member, String chatId,
                                boolean group, String chatName, String channel) {
        Binding binding = find(tenant, appId, chatId, agentKey).orElse(null);
        if (binding == null) {
            String status = group ? (groupAuthRequired ? "pending" : "active") : "active";
            channelJdbc.write(tenant, jdbc -> jdbc.update("""
                    INSERT INTO ch.conversation_binding
                        (id, tenant_id, channel_account_id, external_conversation_id,
                         conversation_type, session_id, agent_key, status, external_name,
                         created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, NULL, ?, ?, ?, now(), now())
                    ON CONFLICT (tenant_id, channel_account_id, external_conversation_id, agent_key)
                    DO NOTHING
                    """, Uuid7.generate(), tenant.tenantId(), appId, chatId,
                    group ? "group" : "p2p", agentKey, status, chatName));
        }
        Optional<String> existing = channelJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT session_id FROM ch.conversation_session
                         WHERE tenant_id = ? AND channel_app_id = ?
                           AND external_conversation_id = ? AND external_user_id = ? AND agent_key = ?
                        """, (rs, rowNum) -> rs.getString("session_id"),
                tenant.tenantId(), appId, chatId, member.id().toString(), agentKey))
                .stream().findFirst();
        if (existing.isPresent()) {
            return existing.get();
        }
        String label = "wecom".equals(channel) ? "企业微信" : "飞书";
        String title = group
                ? label + "群聊 · " + (chatName == null || chatName.isBlank() ? shortId(chatId) : chatName)
                : label + "单聊 · " + member.displayName();
        ChannelRuntimeClient.SessionView session = runtimeClient.createSession(tenant, member.id(),
                roles(member), title, channel);
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                INSERT INTO ch.conversation_session
                    (id, tenant_id, channel_app_id, external_conversation_id, external_user_id,
                     agent_key, session_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, now(), now())
                ON CONFLICT (tenant_id, channel_app_id, external_conversation_id, external_user_id, agent_key)
                DO NOTHING
                """, Uuid7.generate(), tenant.tenantId(), appId, chatId,
                member.id().toString(), agentKey, UUID.fromString(session.id())));
        return channelJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT session_id FROM ch.conversation_session
                         WHERE tenant_id = ? AND channel_app_id = ?
                           AND external_conversation_id = ? AND external_user_id = ? AND agent_key = ?
                        """, (rs, rowNum) -> rs.getString("session_id"),
                tenant.tenantId(), appId, chatId, member.id().toString(), agentKey))
                .stream().findFirst().orElse(session.id());
    }

    /** 返回 false 表示消息早于会话最后一条，应丢弃。 */
    public boolean acceptOrder(TenantContext tenant, ChannelAppConfig app, String chatId,
                               String messageId, long createTime) {
        return acceptOrder(tenant, app.id(), app.agentKey(), chatId, messageId, createTime);
    }

    public boolean acceptOrder(TenantContext tenant, UUID appId, String agentKey, String chatId,
                               String messageId, long createTime) {
        OffsetDateTime at = createTime <= 0 ? OffsetDateTime.now(ZoneOffset.UTC)
                : Instant.ofEpochMilli(createTime).atOffset(ZoneOffset.UTC);
        int updated = channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.conversation_binding
                   SET last_message_at = ?, last_message_id = ?, updated_at = now()
                 WHERE tenant_id = ? AND channel_account_id = ?
                   AND external_conversation_id = ? AND agent_key = ?
                   AND (last_message_at IS NULL OR last_message_at <= ?)
                """, at, messageId, tenant.tenantId(), appId, chatId, agentKey, at));
        return updated > 0;
    }

    public String groupStatus(TenantContext tenant, ChannelAppConfig app, String chatId) {
        return groupStatus(tenant, app.id(), app.agentKey(), chatId, app.groupAuthRequired());
    }

    public String groupStatus(TenantContext tenant, UUID appId, String agentKey, String chatId,
                              boolean groupAuthRequired) {
        Optional<Binding> binding = find(tenant, appId, chatId, agentKey);
        if (binding.isPresent()) {
            return binding.get().status();
        }
        return groupAuthRequired ? "pending" : "active";
    }

    public void ensureGroup(TenantContext tenant, ChannelAppConfig app, String chatId,
                            String chatName, boolean active) {
        String status = active ? (app.groupAuthRequired() ? "pending" : "active") : "invalid";
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                INSERT INTO ch.conversation_binding
                    (id, tenant_id, channel_account_id, external_conversation_id, conversation_type,
                     session_id, agent_key, status, external_name, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'group', NULL, ?, ?, ?, now(), now())
                ON CONFLICT (tenant_id, channel_account_id, external_conversation_id, agent_key)
                DO UPDATE SET status = EXCLUDED.status,
                              external_name = COALESCE(EXCLUDED.external_name,
                                                       ch.conversation_binding.external_name),
                              updated_at = now()
                """, Uuid7.generate(), tenant.tenantId(), app.id(), chatId, app.agentKey(),
                status, chatName));
    }

    public List<GroupView> groups(TenantContext tenant, int pageSize) {
        int limit = Math.min(Math.max(pageSize, 1), 100);
        return channelJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id, external_conversation_id, external_name, status, session_id, updated_at
                          FROM ch.conversation_binding
                         WHERE tenant_id = ? AND conversation_type = 'group'
                         ORDER BY updated_at DESC LIMIT ?
                        """, (rs, rowNum) -> new GroupView(rs.getString("id"),
                        rs.getString("external_conversation_id"), rs.getString("external_name"),
                        rs.getString("status"),
                        rs.getObject("session_id") == null ? null : rs.getObject("session_id").toString(),
                        rs.getObject("updated_at", OffsetDateTime.class)),
                tenant.tenantId(), limit));
    }

    public void authorizeGroup(TenantContext tenant, String chatId, boolean active) {
        int updated = channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.conversation_binding SET status = ?, updated_at = now()
                 WHERE tenant_id = ? AND external_conversation_id = ? AND conversation_type = 'group'
                """, active ? "active" : "invalid", tenant.tenantId(), chatId));
        if (updated == 0) {
            throw new ForgeException(ErrorCodes.CHANNEL_GROUP_UNAUTHORIZED, HttpStatus.NOT_FOUND,
                    "群会话不存在");
        }
    }

    private Optional<Binding> find(TenantContext tenant, UUID appId, String chatId, String agentKey) {
        return channelJdbc.read(tenant, jdbc -> jdbc.query(SELECT,
                        (rs, rowNum) -> map(rs), tenant.tenantId(), appId, chatId, agentKey))
                .stream().findFirst();
    }

    private Binding map(ResultSet rs) throws SQLException {
        return new Binding(rs.getString("id"), rs.getString("session_id"), rs.getString("status"),
                rs.getString("external_name"), rs.getObject("last_message_at", OffsetDateTime.class));
    }

    private Set<String> roles(ChannelMemberView member) {
        return member.roles() == null ? Set.of() : Set.copyOf(member.roles());
    }

    private static String shortId(String value) {
        return value != null && value.length() > 12 ? value.substring(0, 12) + "…" : value;
    }

    private record Binding(String id, String sessionId, String status, String externalName,
                           OffsetDateTime lastMessageAt) {
    }

    public record GroupView(String id, String chatId, String name, String status, String sessionId,
                            OffsetDateTime updatedAt) {
    }
}

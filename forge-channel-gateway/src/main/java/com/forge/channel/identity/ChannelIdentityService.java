package com.forge.channel.identity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.db.ChannelJdbc;
import com.forge.channel.feishu.FeishuApiClient;
import com.forge.channel.feishu.FeishuEventParser;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.identity.ChannelMemberView;
import com.forge.contracts.identity.ResolveMemberRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 飞书身份映射：open_id/union_id 按工号 &gt; 邮箱 &gt; 手机号匹配平台用户。
 *
 * <p>租户由应用配置解析，所有查询带 tenant_id 且受 RLS 约束；未匹配到用户时不回答知识，
 * 只返回绑定引导。绑定关系只在本租户内生效，同一 open_id 在不同租户是不同身份。
 */
@Service
public class ChannelIdentityService {

    private static final Logger log = LoggerFactory.getLogger(ChannelIdentityService.class);
    private static final String SELECT = """
            SELECT id, tenant_id, channel_account_id, external_user_id, union_id, user_id,
                   bind_status, bind_method, display_name, bound_at, last_active_at,
                   bind_attempt, metadata::text AS metadata
              FROM ch.channel_identity
            """;

    private final ChannelJdbc channelJdbc;
    private final ChannelMemberClient memberClient;
    private final FeishuApiClient feishuApiClient;
    private final ObjectMapper objectMapper;

    public ChannelIdentityService(ChannelJdbc channelJdbc, ChannelMemberClient memberClient,
                                  FeishuApiClient feishuApiClient, ObjectMapper objectMapper) {
        this.channelJdbc = channelJdbc;
        this.memberClient = memberClient;
        this.feishuApiClient = feishuApiClient;
        this.objectMapper = objectMapper;
    }

    public BoundIdentity resolve(TenantContext tenant, ChannelAppConfig app,
                                 FeishuEventParser.InboundMessage message) {
        IdentityRow row = findRow(tenant, app.id(), message.senderOpenId()).orElse(null);
        if (row != null && "bound".equals(row.bindStatus()) && row.userId() != null) {
            Optional<ChannelMemberView> member = memberClient.find(tenant.tenantId(), row.userId());
            if (member.isPresent() && "active".equals(member.get().status())) {
                touch(tenant, row.id(), message.senderUnionId());
                return new BoundIdentity(row.id(), message.senderOpenId(), row.unionId(),
                        member.get());
            }
            markUnbound(tenant, row.id(), "平台用户已停用或不存在");
        }
        if (!app.autoBind()) {
            IdentityRow pending = upsert(tenant, app.id(), message.senderOpenId(), message.senderUnionId(),
                    null, "pending", "manual_required", null, "auto_bind_disabled", Map.of());
            throw new UnboundIdentityException(pending.id(), "auto_bind_disabled");
        }
        return autoMatch(tenant, app, message, row);
    }

    public BoundIdentity resolveByOpenId(TenantContext tenant, ChannelAppConfig app, String openId,
                                         String unionId) {
        IdentityRow row = findRow(tenant, app.id(), openId).orElse(null);
        if (row == null || !"bound".equals(row.bindStatus()) || row.userId() == null) {
            throw new UnboundIdentityException(row == null ? null : row.id(), "unbound");
        }
        ChannelMemberView member = memberClient.find(tenant.tenantId(), row.userId())
                .orElseThrow(() -> new UnboundIdentityException(row.id(), "member_missing"));
        return new BoundIdentity(row.id(), openId, unionId, member);
    }

    /** 未绑定用户点「重新检测绑定」：重新拉取通讯录并按工号/邮箱/手机号匹配。 */
    public BoundIdentity retry(TenantContext tenant, ChannelAppConfig app, String openId, String unionId) {
        IdentityRow row = findRow(tenant, app.id(), openId).orElse(null);
        if (row != null && "bound".equals(row.bindStatus()) && row.userId() != null) {
            ChannelMemberView member = memberClient.find(tenant.tenantId(), row.userId())
                    .orElseThrow(() -> new UnboundIdentityException(row.id(), "member_missing"));
            return new BoundIdentity(row.id(), openId, unionId, member);
        }
        FeishuEventParser.InboundMessage synthetic = new FeishuEventParser.InboundMessage(
                null, "", false, openId, null, unionId, "user", "text", "", List.of(), 0, null);
        return autoMatch(tenant, app, synthetic, row);
    }

    public List<ChannelIdentityView> list(TenantContext tenant, String status, int pageSize) {
        requireChannelAdmin(tenant);
        int limit = Math.min(Math.max(pageSize, 1), 100);
        return channelJdbc.read(tenant, jdbc -> {
            StringBuilder sql = new StringBuilder(SELECT)
                    .append(" WHERE tenant_id = ?");
            java.util.List<Object> params = new java.util.ArrayList<>();
            params.add(tenant.tenantId());
            if (status != null && !status.isBlank()) {
                sql.append(" AND bind_status = ?");
                params.add(status);
            }
            sql.append(" ORDER BY last_active_at DESC NULLS LAST, id DESC LIMIT ?");
            params.add(limit);
            return jdbc.query(sql.toString(), (rs, rowNum) -> toView(rs), params.toArray());
        });
    }

    public ChannelIdentityView manualBind(TenantContext tenant, String identityId, UUID userId) {
        requireChannelAdmin(tenant);
        ChannelMemberView member = memberClient.find(tenant.tenantId(), userId)
                .orElseThrow(() -> ForgeException.badRequest(ErrorCodes.MEMBER_NOT_FOUND,
                        "平台用户不存在或已停用"));
        IdentityRow row = channelJdbc.read(tenant, jdbc -> jdbc.query(SELECT
                        + " WHERE tenant_id = ? AND id = ?",
                (rs, rowNum) -> map(rs), tenant.tenantId(), parseIdentityId(identityId)))
                .stream().findFirst()
                .orElseThrow(() -> ForgeException.notFound(ErrorCodes.CHANNEL_IDENTITY_UNBOUND, "渠道身份不存在"));
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.channel_identity
                   SET user_id = ?, bind_status = 'bound', bind_method = 'manual',
                       display_name = ?, bound_at = now(), last_active_at = now(),
                       bind_attempt = 'manual', metadata = metadata - 'pendingQuestion',
                       updated_at = now()
                 WHERE tenant_id = ? AND id = ?
                """, member.id(), member.displayName(), tenant.tenantId(), row.id()));
        return channelJdbc.read(tenant, jdbc -> jdbc.query(SELECT + " WHERE tenant_id = ? AND id = ?",
                        (rs, rowNum) -> toView(rs), tenant.tenantId(), row.id()))
                .stream().findFirst().orElseThrow();
    }

    public void recordPendingQuestion(TenantContext tenant, UUID identityId, String question,
                                      String chatId, boolean group) {
        if (identityId == null || question == null || question.isBlank()) {
            return;
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("pendingQuestion", question.length() > 500 ? question.substring(0, 500) : question);
        metadata.put("pendingChatId", chatId);
        metadata.put("pendingGroup", group);
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.channel_identity SET metadata = metadata || ?::jsonb, updated_at = now()
                 WHERE tenant_id = ? AND id = ?
                """, writeJson(metadata), tenant.tenantId(), identityId));
    }

    public Optional<PendingQuestion> pendingQuestion(TenantContext tenant, UUID identityId) {
        return findRowById(tenant, identityId).flatMap(row -> {
            Map<String, Object> metadata = readJson(row.metadata());
            Object question = metadata.get("pendingQuestion");
            if (question == null || String.valueOf(question).isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new PendingQuestion(String.valueOf(question),
                    String.valueOf(metadata.getOrDefault("pendingChatId", "")),
                    Boolean.parseBoolean(String.valueOf(metadata.getOrDefault("pendingGroup", false)))));
        });
    }

    public void clearPendingQuestion(TenantContext tenant, UUID identityId) {
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.channel_identity SET metadata = metadata - 'pendingQuestion',
                       updated_at = now()
                 WHERE tenant_id = ? AND id = ?
                """, tenant.tenantId(), identityId));
    }

    public Optional<BoundIdentity> findByUserId(TenantContext tenant, UUID appId, UUID userId) {
        List<IdentityRow> rows = channelJdbc.read(tenant, jdbc -> jdbc.query(SELECT
                        + " WHERE tenant_id = ? AND channel_account_id = ? AND user_id = ?"
                        + " AND bind_status = 'bound' ORDER BY last_active_at DESC NULLS LAST LIMIT 1",
                (rs, rowNum) -> map(rs), tenant.tenantId(), appId, userId));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        IdentityRow row = rows.get(0);
        return memberClient.find(tenant.tenantId(), userId)
                .map(member -> new BoundIdentity(row.id(), row.openId(), row.unionId(), member));
    }

    private BoundIdentity autoMatch(TenantContext tenant, ChannelAppConfig app,
                                    FeishuEventParser.InboundMessage message, IdentityRow existing) {
        FeishuApiClient.FeishuUserProfile profile;
        try {
            profile = feishuApiClient.userProfile(app, message.senderOpenId());
        } catch (RuntimeException ex) {
            log.warn("飞书通讯录读取失败 openId={}：{}", message.senderOpenId(), ex.getMessage());
            IdentityRow pending = upsert(tenant, app.id(), message.senderOpenId(),
                    message.senderUnionId(), null, "pending", "contact_unavailable", null,
                    "contact_unavailable", Map.of("lastAttemptAt",
                            OffsetDateTime.now().toString()));
            throw new UnboundIdentityException(pending.id(), "contact_unavailable");
        }
        ResolveMemberRequest request = new ResolveMemberRequest(profile.employeeNo(), profile.email(),
                profile.mobile());
        if (request.isEmpty()) {
            IdentityRow pending = upsert(tenant, app.id(), message.senderOpenId(),
                    message.senderUnionId(), null, "pending", "profile_incomplete", profile.name(),
                    "profile_incomplete", Map.of("lastAttemptAt", OffsetDateTime.now().toString()));
            throw new UnboundIdentityException(pending.id(), "profile_incomplete");
        }
        try {
            ChannelMemberView member = memberClient.resolve(tenant.tenantId(), request);
            IdentityRow bound = upsert(tenant, app.id(), message.senderOpenId(),
                    message.senderUnionId(), member.id(), "bound", "auto_" + member.matchedBy(),
                    member.displayName(), member.matchedBy(), Map.of("lastAttemptAt",
                            OffsetDateTime.now().toString()));
            return new BoundIdentity(bound.id(), message.senderOpenId(), message.senderUnionId(), member);
        } catch (ChannelMemberClient.MemberNotFoundException ex) {
            IdentityRow pending = upsert(tenant, app.id(), message.senderOpenId(),
                    message.senderUnionId(), null, "pending", "no_match", profile.name(),
                    "no_match", Map.of("lastAttemptAt", OffsetDateTime.now().toString(),
                            "triedFields", List.of("employee_id", "email", "phone")));
            throw new UnboundIdentityException(pending.id(), "no_match");
        } catch (RuntimeException ex) {
            log.warn("成员匹配服务不可用 tenant={}：{}", tenant.tenantId(), ex.getMessage());
            IdentityRow pending = existing != null ? existing
                    : upsert(tenant, app.id(), message.senderOpenId(), message.senderUnionId(),
                            null, "pending", "member_service_unavailable", profile.name(),
                            "member_service_unavailable", Map.of());
            throw new UnboundIdentityException(pending.id(), "member_service_unavailable");
        }
    }

    private Optional<IdentityRow> findRow(TenantContext tenant, UUID appId, String openId) {
        if (openId == null) {
            return Optional.empty();
        }
        return channelJdbc.read(tenant, jdbc -> jdbc.query(SELECT
                                + " WHERE tenant_id = ? AND channel_account_id = ? AND external_user_id = ?",
                        (rs, rowNum) -> map(rs), tenant.tenantId(), appId, openId))
                .stream().findFirst();
    }

    private Optional<IdentityRow> findRowById(TenantContext tenant, UUID id) {
        if (id == null) {
            return Optional.empty();
        }
        return channelJdbc.read(tenant, jdbc -> jdbc.query(SELECT
                                + " WHERE tenant_id = ? AND id = ?",
                        (rs, rowNum) -> map(rs), tenant.tenantId(), id))
                .stream().findFirst();
    }

    private IdentityRow upsert(TenantContext tenant, UUID appId, String openId, String unionId,
                               UUID userId, String bindStatus, String bindMethod, String displayName,
                               String attempt, Map<String, Object> metadata) {
        UUID id = Uuid7.generate();
        String metadataJson = writeJson(metadata);
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                INSERT INTO ch.channel_identity
                    (id, tenant_id, channel_account_id, external_user_id, union_id, user_id,
                     bind_status, bind_method, display_name, bound_at, last_active_at, bind_attempt,
                     metadata, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                        now(), ?, ?::jsonb, now(), now())
                ON CONFLICT (tenant_id, channel_account_id, external_user_id) DO UPDATE
                   SET union_id = COALESCE(EXCLUDED.union_id, ch.channel_identity.union_id),
                       user_id = EXCLUDED.user_id,
                       bind_status = EXCLUDED.bind_status,
                       bind_method = EXCLUDED.bind_method,
                       display_name = COALESCE(EXCLUDED.display_name, ch.channel_identity.display_name),
                       bound_at = CASE WHEN EXCLUDED.bind_status = 'bound' THEN now()
                                       ELSE ch.channel_identity.bound_at END,
                       last_active_at = now(),
                       bind_attempt = EXCLUDED.bind_attempt,
                       metadata = ch.channel_identity.metadata || EXCLUDED.metadata,
                       updated_at = now()
                """, id, tenant.tenantId(), appId, openId, unionId, userId, bindStatus, bindMethod,
                displayName, "bound".equals(bindStatus) ? OffsetDateTime.now() : null,
                attempt, metadataJson));
        return findRow(tenant, appId, openId).orElseThrow();
    }

    private void touch(TenantContext tenant, UUID id, String unionId) {
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.channel_identity
                   SET last_active_at = now(), union_id = COALESCE(?, union_id), updated_at = now()
                 WHERE tenant_id = ? AND id = ?
                """, unionId, tenant.tenantId(), id));
    }

    private void markUnbound(TenantContext tenant, UUID id, String reason) {
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.channel_identity
                   SET bind_status = 'unbound', bind_attempt = ?, updated_at = now()
                 WHERE tenant_id = ? AND id = ?
                """, reason, tenant.tenantId(), id));
    }

    private IdentityRow map(ResultSet rs) throws SQLException {
        return new IdentityRow(
                rs.getObject("id", UUID.class),
                rs.getObject("channel_account_id", UUID.class),
                rs.getString("external_user_id"),
                rs.getString("union_id"),
                rs.getObject("user_id", UUID.class),
                rs.getString("bind_status"),
                rs.getString("bind_method"),
                rs.getString("display_name"),
                rs.getObject("bound_at", OffsetDateTime.class),
                rs.getObject("last_active_at", OffsetDateTime.class),
                rs.getString("bind_attempt"),
                rs.getString("metadata"));
    }

    private ChannelIdentityView toView(ResultSet rs) throws SQLException {
        return new ChannelIdentityView(rs.getString("id"), rs.getString("external_user_id"),
                rs.getString("union_id"),
                rs.getObject("user_id") == null ? null : rs.getObject("user_id").toString(),
                rs.getString("display_name"), rs.getString("bind_status"), rs.getString("bind_method"),
                rs.getString("bind_attempt"), rs.getObject("bound_at", OffsetDateTime.class),
                rs.getObject("last_active_at", OffsetDateTime.class));
    }

    private void requireChannelAdmin(TenantContext tenant) {
        if (!tenant.hasRole("channel_admin") && !tenant.hasRole("tenant_admin")
                && !tenant.hasRole("tenant_owner")) {
            throw ForgeException.forbidden("需要渠道管理员或租户管理员角色");
        }
    }

    private UUID parseIdentityId(String value) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException ex) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "渠道身份 ID 不合法");
        }
    }

    private String writeJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "渠道身份元数据序列化失败", ex);
        }
    }

    private Map<String, Object> readJson(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception ex) {
            return Map.of();
        }
    }

    public record BoundIdentity(UUID identityId, String openId, String unionId,
                                ChannelMemberView member) {
    }

    public record PendingQuestion(String question, String chatId, boolean group) {
    }

    public static class UnboundIdentityException extends RuntimeException {
        private final UUID identityId;
        private final String reason;

        public UnboundIdentityException(UUID identityId, String reason) {
            super(reason);
            this.identityId = identityId;
            this.reason = reason;
        }

        public UUID identityId() {
            return identityId;
        }

        public String reason() {
            return reason;
        }
    }

    private record IdentityRow(UUID id, UUID appId, String openId, String unionId, UUID userId,
                               String bindStatus, String bindMethod, String displayName,
                               OffsetDateTime boundAt, OffsetDateTime lastActiveAt,
                               String attempt, String metadata) {
    }
}

package com.forge.channel.identity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.app.WeComAppConfig;
import com.forge.channel.db.ChannelJdbc;
import com.forge.channel.wecom.WeComApiClient;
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
import org.springframework.stereotype.Service;

/**
 * 企业微信身份映射：userid 经通讯录读取「别名（常作工号）→ 邮箱 → 手机号」，
 * 按 工号 &gt; 邮箱 &gt; 手机号 匹配平台用户（与飞书优先级一致）。
 *
 * <p>未匹配不回答知识，只返回绑定引导；企业微信通讯录状态为离职/禁用时直接拒绝，
 * 并解除原绑定，避免离职账号继续读取知识。所有查询带 tenant_id 且受 RLS 约束。
 */
@Service
public class WeComIdentityService {

    private static final Logger log = LoggerFactory.getLogger(WeComIdentityService.class);
    private static final String SELECT = """
            SELECT id, tenant_id, channel_account_id, external_user_id, user_id,
                   bind_status, bind_method, display_name, metadata::text AS metadata
              FROM ch.channel_identity
            """;

    private final ChannelJdbc channelJdbc;
    private final ChannelMemberClient memberClient;
    private final WeComApiClient apiClient;
    private final ObjectMapper objectMapper;

    public WeComIdentityService(ChannelJdbc channelJdbc, ChannelMemberClient memberClient,
                                WeComApiClient apiClient, ObjectMapper objectMapper) {
        this.channelJdbc = channelJdbc;
        this.memberClient = memberClient;
        this.apiClient = apiClient;
        this.objectMapper = objectMapper;
    }

    public BoundIdentity resolve(TenantContext tenant, WeComAppConfig app, String userId) {
        IdentityRow row = findRow(tenant, app.id(), userId).orElse(null);
        if (row != null && "bound".equals(row.bindStatus()) && row.platformUserId() != null) {
            Optional<ChannelMemberView> member = memberClient.find(tenant.tenantId(),
                    row.platformUserId());
            if (member.isPresent() && "active".equals(member.get().status())) {
                touch(tenant, row.id());
                return new BoundIdentity(row.id(), userId, member.get());
            }
            markUnbound(tenant, row.id(), "member_inactive");
            throw new UnboundIdentityException(row.id(), "member_inactive");
        }
        if (!app.autoBind()) {
            IdentityRow pending = upsert(tenant, app.id(), userId, null, "pending",
                    "manual_required", null, "auto_bind_disabled",
                    Map.of("lastAttemptAt", OffsetDateTime.now().toString()));
            throw new UnboundIdentityException(pending.id(), "auto_bind_disabled");
        }
        return autoMatch(tenant, app, userId, row);
    }

    public void recordPendingQuestion(TenantContext tenant, UUID identityId, String question) {
        if (identityId == null || question == null || question.isBlank()) {
            return;
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("pendingQuestion",
                question.length() > 500 ? question.substring(0, 500) : question);
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.channel_identity SET metadata = metadata || ?::jsonb, updated_at = now()
                 WHERE tenant_id = ? AND id = ?
                """, writeJson(metadata), tenant.tenantId(), identityId));
    }

    private BoundIdentity autoMatch(TenantContext tenant, WeComAppConfig app, String userId,
                                    IdentityRow existing) {
        WeComApiClient.WeComUser profile;
        try {
            profile = apiClient.userProfile(app, userId);
        } catch (RuntimeException ex) {
            log.warn("企业微信通讯录读取失败 userId={}：{}", userId, ex.getMessage());
            IdentityRow pending = upsert(tenant, app.id(), userId, null, "pending",
                    "contact_unavailable", null, "contact_unavailable",
                    Map.of("lastAttemptAt", OffsetDateTime.now().toString()));
            throw new UnboundIdentityException(pending.id(), "contact_unavailable");
        }
        if (profile.left()) {
            bindStatus(tenant, existing, app, userId, profile, "member_left");
            throw new UnboundIdentityException(existing == null ? null : existing.id(), "member_left");
        }
        if (profile.disabled()) {
            bindStatus(tenant, existing, app, userId, profile, "member_disabled");
            throw new UnboundIdentityException(existing == null ? null : existing.id(),
                    "member_disabled");
        }
        ResolveMemberRequest request = new ResolveMemberRequest(profile.alias(), profile.email(),
                profile.mobile());
        if (request.isEmpty()) {
            IdentityRow pending = upsert(tenant, app.id(), userId, null, "pending",
                    "profile_incomplete", profile.name(), "profile_incomplete",
                    Map.of("lastAttemptAt", OffsetDateTime.now().toString()));
            throw new UnboundIdentityException(pending.id(), "profile_incomplete");
        }
        try {
            ChannelMemberView member = memberClient.resolve(tenant.tenantId(), request);
            IdentityRow bound = upsert(tenant, app.id(), userId, member.id(), "bound",
                    "auto_" + member.matchedBy(), member.displayName(), member.matchedBy(),
                    Map.of("lastAttemptAt", OffsetDateTime.now().toString(),
                            "wecomStatus", profile.status()));
            return new BoundIdentity(bound.id(), userId, member);
        } catch (ChannelMemberClient.MemberNotFoundException ex) {
            IdentityRow pending = upsert(tenant, app.id(), userId, null, "pending", "no_match",
                    profile.name(), "no_match",
                    Map.of("lastAttemptAt", OffsetDateTime.now().toString(),
                            "triedFields", List.of("employee_id", "email", "phone")));
            throw new UnboundIdentityException(pending.id(), "no_match");
        } catch (RuntimeException ex) {
            log.warn("成员匹配服务不可用 tenant={}：{}", tenant.tenantId(), ex.getMessage());
            IdentityRow pending = existing != null ? existing
                    : upsert(tenant, app.id(), userId, null, "pending",
                    "member_service_unavailable", profile.name(), "member_service_unavailable",
                    Map.of());
            throw new UnboundIdentityException(pending.id(), "member_service_unavailable");
        }
    }

    /** 离职/停用：保留历史会话，但解除绑定并记录原因，后续消息只发引导。 */
    private void bindStatus(TenantContext tenant, IdentityRow existing, WeComAppConfig app,
                            String userId, WeComApiClient.WeComUser profile, String reason) {
        if (existing != null && "bound".equals(existing.bindStatus())) {
            markUnbound(tenant, existing.id(), reason);
            return;
        }
        upsert(tenant, app.id(), userId, null, "unbound", "contact_" + reason, profile.name(), reason,
                Map.of("lastAttemptAt", OffsetDateTime.now().toString(),
                        "wecomStatus", profile.status()));
    }

    private Optional<IdentityRow> findRow(TenantContext tenant, UUID appId, String userId) {
        if (userId == null) {
            return Optional.empty();
        }
        return channelJdbc.read(tenant, jdbc -> jdbc.query(SELECT
                                + " WHERE tenant_id = ? AND channel_account_id = ? AND external_user_id = ?",
                        (rs, rowNum) -> map(rs), tenant.tenantId(), appId, userId))
                .stream().findFirst();
    }

    private IdentityRow upsert(TenantContext tenant, UUID appId, String userId, UUID platformUserId,
                               String bindStatus, String bindMethod, String displayName,
                               String attempt, Map<String, Object> metadata) {
        UUID id = Uuid7.generate();
        String metadataJson = writeJson(metadata);
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                INSERT INTO ch.channel_identity
                    (id, tenant_id, channel_account_id, external_user_id, union_id, user_id,
                     bind_status, bind_method, display_name, bound_at, last_active_at, bind_attempt,
                     metadata, created_at, updated_at)
                VALUES (?, ?, ?, ?, NULL, ?, ?, ?, ?,
                        CASE WHEN ? = 'bound' THEN now() ELSE NULL END,
                        now(), ?, ?::jsonb, now(), now())
                ON CONFLICT (tenant_id, channel_account_id, external_user_id) DO UPDATE
                   SET user_id = EXCLUDED.user_id,
                       bind_status = EXCLUDED.bind_status,
                       bind_method = EXCLUDED.bind_method,
                       display_name = COALESCE(EXCLUDED.display_name,
                                               ch.channel_identity.display_name),
                       bound_at = CASE WHEN EXCLUDED.bind_status = 'bound' THEN now()
                                       ELSE ch.channel_identity.bound_at END,
                       last_active_at = now(),
                       bind_attempt = EXCLUDED.bind_attempt,
                       metadata = ch.channel_identity.metadata || EXCLUDED.metadata,
                       updated_at = now()
                """, id, tenant.tenantId(), appId, userId, platformUserId, bindStatus, bindMethod,
                displayName, bindStatus, attempt, metadataJson));
        return findRow(tenant, appId, userId).orElseThrow();
    }

    private void touch(TenantContext tenant, UUID id) {
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.channel_identity SET last_active_at = now(), updated_at = now()
                 WHERE tenant_id = ? AND id = ?
                """, tenant.tenantId(), id));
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
                rs.getObject("user_id", UUID.class),
                rs.getString("bind_status"),
                rs.getString("bind_method"),
                rs.getString("display_name"),
                rs.getString("metadata"));
    }

    private String writeJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "渠道身份元数据序列化失败", ex);
        }
    }

    public record BoundIdentity(UUID identityId, String userId, ChannelMemberView member) {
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

    private record IdentityRow(UUID id, UUID appId, String externalUserId, UUID platformUserId,
                               String bindStatus, String bindMethod, String displayName,
                               String metadata) {
    }
}

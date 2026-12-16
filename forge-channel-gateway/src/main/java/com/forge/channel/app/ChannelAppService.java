package com.forge.channel.app;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.config.ChannelProperties;
import com.forge.channel.crypto.ChannelSecretCipher;
import com.forge.channel.db.ChannelJdbc;
import com.forge.channel.feishu.FeishuApiClient;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 飞书自建应用配置：按租户保存，App Secret / Encrypt Key / Verification Token
 * 使用 AES-256-GCM 加密落库；控制台只返回掩码与配置状态。
 */
@Service
public class ChannelAppService {

    private static final Logger log = LoggerFactory.getLogger(ChannelAppService.class);
    public static final String ACCOUNT_KEY = "feishu";
    private static final String CHANNEL_TYPE = "feishu";
    private static final String SELECT = """
            SELECT id, tenant_id, account_key, name, app_id, secret_cipher, encrypt_key_cipher,
                   verification_token_cipher, public_base_url, status, config::text AS config,
                   last_event_at, last_verified_at, last_error, updated_at
              FROM ch.channel_app
             WHERE tenant_id = ? AND channel_type = ? AND account_key = ?
            """;

    private final ChannelJdbc channelJdbc;
    private final ChannelSecretCipher cipher;
    private final ChannelProperties properties;
    private final FeishuApiClient feishuApiClient;
    private final ChannelAuditClient auditClient;
    private final ObjectMapper objectMapper;

    public ChannelAppService(ChannelJdbc channelJdbc, ChannelSecretCipher cipher, ChannelProperties properties,
                             FeishuApiClient feishuApiClient, ChannelAuditClient auditClient,
                             ObjectMapper objectMapper) {
        this.channelJdbc = channelJdbc;
        this.cipher = cipher;
        this.properties = properties;
        this.feishuApiClient = feishuApiClient;
        this.auditClient = auditClient;
        this.objectMapper = objectMapper;
    }

    public Optional<ChannelAppConfig> find(TenantContext tenant, String accountKey) {
        return channelJdbc.read(tenant, jdbc -> find(jdbc, tenant.tenantId(), accountKey));
    }

    public Optional<ChannelAppConfig> findFirst(TenantContext tenant) {
        List<ChannelAppConfig> apps = channelJdbc.read(tenant, jdbc -> jdbc.query(SELECT,
                (rs, rowNum) -> map(rs), tenant.tenantId(), CHANNEL_TYPE, ACCOUNT_KEY));
        return apps.stream().findFirst();
    }

    public Optional<ChannelAppConfig> findById(TenantContext tenant, UUID appId) {
        List<ChannelAppConfig> apps = channelJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id, tenant_id, account_key, name, app_id, secret_cipher, encrypt_key_cipher,
                               verification_token_cipher, public_base_url, status, config::text AS config,
                               last_event_at, last_verified_at, last_error, updated_at
                          FROM ch.channel_app
                         WHERE tenant_id = ? AND id = ?
                        """, (rs, rowNum) -> map(rs), tenant.tenantId(), appId));
        return apps.stream().findFirst();
    }

    public ChannelAppView get(TenantContext tenant) {
        return find(tenant, ACCOUNT_KEY).map(this::toView).orElseGet(() -> emptyView(tenant));
    }

    public ChannelAppView save(TenantContext tenant, SaveChannelAppRequest request) {
        requireAdmin(tenant);
        String appId = trimToNull(request.appId());
        if (appId == null) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "App ID 不能为空");
        }
        validateSecret("App Secret", request.appSecret(), 16, 128);
        validateSecret("Encrypt Key", request.encryptKey(), 16, 128);
        validateSecret("Verification Token", request.verificationToken(), 8, 128);
        String publicBaseUrl = trimToNull(request.publicBaseUrl());
        validateCallbackBase(publicBaseUrl);

        ChannelAppConfig existing = find(tenant, ACCOUNT_KEY).orElse(null);
        byte[] secretCipher = request.appSecret() == null || request.appSecret().isBlank()
                ? (existing == null ? null : cipher.encrypt(existing.appSecret()))
                : cipher.encrypt(request.appSecret().trim());
        byte[] encryptCipher = request.encryptKey() == null || request.encryptKey().isBlank()
                ? (existing == null ? null : cipher.encrypt(existing.encryptKey()))
                : cipher.encrypt(request.encryptKey().trim());
        byte[] tokenCipher = request.verificationToken() == null || request.verificationToken().isBlank()
                ? (existing == null ? null : cipher.encrypt(existing.verificationToken()))
                : cipher.encrypt(request.verificationToken().trim());

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("autoBind", request.autoBind() == null
                ? (existing == null || existing.autoBind()) : request.autoBind());
        config.put("unboundPolicy", request.unboundPolicy() == null
                ? (existing == null ? "guide" : existing.unboundPolicy()) : request.unboundPolicy());
        config.put("groupAuthRequired", request.groupAuthRequired() == null
                ? (existing != null && existing.groupAuthRequired()) : request.groupAuthRequired());
        config.put("allowedGroupIds", normalizeGroups(request.allowedGroupIds() == null
                ? (existing == null ? List.of() : existing.allowedGroupIds())
                : request.allowedGroupIds()));
        config.put("agentKey", request.agentKey() == null || request.agentKey().isBlank()
                ? (existing == null ? "default" : existing.agentKey()) : request.agentKey().trim());
        String configJson = writeJson(config);

        ChannelAppConfig saved = channelJdbc.write(tenant, jdbc -> {
            if (existing == null) {
                UUID id = Uuid7.generate();
                jdbc.update("""
                        INSERT INTO ch.channel_app
                            (id, tenant_id, channel_type, account_key, name, app_id, secret_cipher,
                             encrypt_key_cipher, verification_token_cipher, public_base_url, status,
                             config, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'active', ?::jsonb, now(), now())
                        """, id, tenant.tenantId(), CHANNEL_TYPE, ACCOUNT_KEY,
                        trimToNull(request.name()) == null ? "飞书自建应用" : request.name().trim(),
                        appId, secretCipher, encryptCipher, tokenCipher,
                        publicBaseUrl, configJson);
            } else {
                jdbc.update("""
                        UPDATE ch.channel_app
                           SET name = ?, app_id = ?, secret_cipher = ?, encrypt_key_cipher = ?,
                               verification_token_cipher = ?, public_base_url = ?,
                               config = ?::jsonb, updated_at = now()
                         WHERE tenant_id = ? AND channel_type = ? AND account_key = ?
                        """,
                        trimToNull(request.name()) == null ? existing.name() : request.name().trim(),
                        appId, secretCipher, encryptCipher, tokenCipher, publicBaseUrl, configJson,
                        tenant.tenantId(), CHANNEL_TYPE, ACCOUNT_KEY);
            }
            return find(jdbc, tenant.tenantId(), ACCOUNT_KEY)
                    .orElseThrow(() -> ForgeException.internal(ErrorCodes.INTERNAL_ERROR,
                            "渠道配置保存后读取失败", null));
        });
        auditClient.record(tenant, String.valueOf(tenant.userId()), "channel.account.update",
                "channel_account", saved.id().toString(),
                Map.of("appId", saved.appId(), "status", saved.status(),
                        "hasAppSecret", saved.appSecret() != null,
                        "hasEncryptKey", saved.encryptKey() != null,
                        "callbackBaseUrl", saved.publicBaseUrl() == null ? "" : saved.publicBaseUrl()));
        return toView(saved);
    }

    public ChannelStatusView status(TenantContext tenant) {
        requireAdmin(tenant);
        Optional<ChannelAppConfig> app = find(tenant, ACCOUNT_KEY);
        if (app.isEmpty()) {
            return new ChannelStatusView("not_configured", false, false, callbackUrl(tenant),
                    null, null, null, checks(null, false));
        }
        ChannelAppConfig config = app.get();
        return new ChannelStatusView(statusOf(config), config.hasInboundSecrets(), config.enabled(),
                callbackUrl(tenant, config), config.lastEventAt(), config.lastVerifiedAt(),
                config.lastError(), checks(config, false));
    }

    /** 连接自检：只读取令牌与机器人信息，不发消息；结果写回状态与审计。 */
    public ChannelStatusView selfcheck(TenantContext tenant) {
        requireAdmin(tenant);
        ChannelAppConfig config = find(tenant, ACCOUNT_KEY).orElseThrow(() -> new ForgeException(
                ErrorCodes.CHANNEL_APP_NOT_FOUND, HttpStatus.NOT_FOUND, "尚未配置飞书应用"));
        List<ChannelStatusView.Check> checks = checks(config, true);
        boolean failed = checks.stream().anyMatch(check -> "fail".equals(check.status()));
        String error = failed
                ? checks.stream().filter(check -> "fail".equals(check.status()))
                        .map(ChannelStatusView.Check::detail).findFirst().orElse("自检失败")
                : null;
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.channel_app
                   SET last_verified_at = CASE WHEN ?::boolean THEN last_verified_at ELSE now() END,
                       last_error = ?, updated_at = now()
                 WHERE tenant_id = ? AND channel_type = ? AND account_key = ?
                """, failed, error, tenant.tenantId(), CHANNEL_TYPE, ACCOUNT_KEY));
        auditClient.record(tenant, String.valueOf(tenant.userId()), "channel.account.selfcheck",
                "channel_account", config.id().toString(), failed ? "error" : "success", error,
                Map.of("checks", checks.size(), "failed", failed));
        ChannelAppConfig refreshed = find(tenant, ACCOUNT_KEY).orElse(config);
        return new ChannelStatusView(statusOf(refreshed), refreshed.hasInboundSecrets(),
                refreshed.enabled(), callbackUrl(tenant, refreshed), refreshed.lastEventAt(),
                refreshed.lastVerifiedAt(), refreshed.lastError(), checks);
    }

    public TestSendResult testSend(TenantContext tenant, TestSendRequest request) {
        requireAdmin(tenant);
        String openId = trimToNull(request.openId());
        String chatId = trimToNull(request.chatId());
        if (openId == null && chatId == null) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "请填写 open_id 或 chat_id");
        }
        ChannelAppConfig config = find(tenant, ACCOUNT_KEY).orElseThrow(() -> new ForgeException(
                ErrorCodes.CHANNEL_APP_NOT_FOUND, HttpStatus.NOT_FOUND, "尚未配置飞书应用"));
        if (!config.hasCredentials()) {
            throw new ForgeException(ErrorCodes.CHANNEL_CONFIG_INCOMPLETE, HttpStatus.CONFLICT,
                    "App ID 与 App Secret 未配置完整，无法发送测试消息");
        }
        String type = openId == null ? "chat_id" : "open_id";
        String receiveId = openId == null ? chatId : openId;
        String text = trimToNull(request.text()) == null
                ? "Forge 渠道自检：这是一条测试消息。" : request.text().trim();
        long started = System.currentTimeMillis();
        try {
            String messageId = feishuApiClient.sendText(config, receiveId, type, text);
            long latency = System.currentTimeMillis() - started;
            auditClient.record(tenant, String.valueOf(tenant.userId()), "channel.account.test",
                    "channel_account", config.id().toString(),
                    Map.of("receiveIdType", type, "sent", true, "latencyMs", latency));
            return new TestSendResult(true, type, messageId, latency, null, null,
                    OffsetDateTime.now(ZoneOffset.UTC));
        } catch (FeishuApiClient.FeishuApiException ex) {
            long latency = System.currentTimeMillis() - started;
            auditClient.record(tenant, String.valueOf(tenant.userId()), "channel.account.test",
                    "channel_account", config.id().toString(), "error", "FEISHU_API_" + ex.code(),
                    Map.of("receiveIdType", type, "sent", false, "latencyMs", latency));
            return new TestSendResult(false, type, null, latency,
                    ErrorCodes.CHANNEL_TEST_FAILED, ex.getMessage(), OffsetDateTime.now(ZoneOffset.UTC));
        }
    }

    public void markEvent(UUID tenantId) {
        TenantContext tenant = systemTenant(tenantId);
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.channel_app SET last_event_at = now()
                 WHERE tenant_id = ? AND channel_type = ? AND account_key = ?
                """, tenantId, CHANNEL_TYPE, ACCOUNT_KEY));
    }

    public void markVerified(UUID tenantId) {
        TenantContext tenant = systemTenant(tenantId);
        channelJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE ch.channel_app
                   SET last_verified_at = now(), last_error = NULL
                 WHERE tenant_id = ? AND channel_type = ? AND account_key = ?
                """, tenantId, CHANNEL_TYPE, ACCOUNT_KEY));
    }

    private List<ChannelStatusView.Check> checks(ChannelAppConfig config, boolean deep) {
        List<ChannelStatusView.Check> checks = new ArrayList<>();
        checks.add(check("encryption_key", "凭据加密密钥", cipher.available(),
                cipher.available() ? "已配置" : "缺少 FORGE_CHANNEL_ENCRYPTION_KEY，无法保存/读取凭据"));
        boolean configured = config != null && config.hasCredentials();
        checks.add(check("credentials", "App ID / Secret", configured,
                configured ? "已配置" : "未配置，渠道入站与出站均停用"));
        boolean inbound = config != null && config.hasInboundSecrets();
        checks.add(check("inbound_secrets", "Encrypt Key / Verification Token", inbound,
                inbound ? "已配置，可验签与解密" : "未配置完整，飞书事件回调将被拒绝"));
        boolean enabled = config != null && config.enabled();
        checks.add(check("enabled", "渠道状态", enabled,
                enabled ? "已启用" : "未启用或未保存配置"));
        String base = config == null ? properties.publicBaseUrl() : config.publicBaseUrl();
        if (base == null || base.isBlank()) {
            base = properties.publicBaseUrl();
        }
        boolean https = base.startsWith("https://")
                || base.startsWith("http://localhost") || base.startsWith("http://127.0.0.1");
        checks.add(check("callback_url", "回调地址", https,
                https ? base + "（本地 http 仅用于开发）" : "公网回调必须使用 HTTPS"));
        if (!deep) {
            checks.add(new ChannelStatusView.Check("feishu_api", "飞书接口连通性",
                    "unknown", "点击「连接自检」读取 tenant_access_token 与机器人信息"));
        } else if (config == null || !config.hasCredentials()) {
            checks.add(new ChannelStatusView.Check("feishu_api", "飞书接口连通性",
                    "fail", "缺少 App ID / App Secret"));
        } else {
            try {
                feishuApiClient.tenantAccessToken(config);
                feishuApiClient.botOpenId(config);
                checks.add(new ChannelStatusView.Check("feishu_api", "飞书接口连通性",
                        "pass", "tenant_access_token 与机器人信息读取成功"));
            } catch (RuntimeException ex) {
                checks.add(new ChannelStatusView.Check("feishu_api", "飞书接口连通性",
                        "fail", "飞书接口调用失败：" + ex.getMessage()));
            }
        }
        return checks;
    }

    private ChannelStatusView.Check check(String key, String label, boolean pass, String detail) {
        return new ChannelStatusView.Check(key, label, pass ? "pass" : "fail", detail);
    }

    private String statusOf(ChannelAppConfig config) {
        if (!config.enabled()) {
            return "disabled";
        }
        if (!config.hasCredentials()) {
            return "not_configured";
        }
        if (!config.hasInboundSecrets()) {
            return "incomplete";
        }
        return config.lastError() == null ? "ready" : "error";
    }

    private String callbackUrl(TenantContext tenant) {
        return properties.publicBaseUrl().replaceAll("/$", "")
                + "/channels/feishu/" + tenant.tenantId() + "/" + ACCOUNT_KEY + "/events";
    }

    private String callbackUrl(TenantContext tenant, ChannelAppConfig config) {
        return config.callbackUrl(properties.publicBaseUrl());
    }

    private ChannelAppView emptyView(TenantContext tenant) {
        return new ChannelAppView(ACCOUNT_KEY, "飞书自建应用", null, "not_configured", false, false,
                false, false, false, null, null, null, callbackUrl(tenant), properties.publicBaseUrl(),
                cipher.available(), true, "guide", false, List.of(), "default",
                null, null, null, null);
    }

    private ChannelAppView toView(ChannelAppConfig config) {
        String status = statusOf(config);
        return new ChannelAppView(config.accountKey(), config.name(), config.appId(), status,
                config.hasInboundSecrets(), config.enabled(),
                config.appSecret() != null, config.encryptKey() != null,
                config.verificationToken() != null,
                ChannelSecretCipher.mask(config.appSecret()),
                ChannelSecretCipher.mask(config.encryptKey()),
                ChannelSecretCipher.mask(config.verificationToken()),
                config.callbackUrl(properties.publicBaseUrl()), config.publicBaseUrl(),
                cipher.available(), config.autoBind(), config.unboundPolicy(),
                config.groupAuthRequired(), config.allowedGroupIds(), config.agentKey(),
                config.lastEventAt(), config.lastVerifiedAt(), config.lastError(), config.updatedAt());
    }

    private Optional<ChannelAppConfig> find(JdbcTemplate jdbc, UUID tenantId, String accountKey) {
        List<ChannelAppConfig> rows = jdbc.query(SELECT, (rs, rowNum) -> map(rs),
                tenantId, CHANNEL_TYPE, accountKey);
        return rows.stream().findFirst();
    }

    private ChannelAppConfig map(ResultSet rs) throws SQLException {
        Map<String, Object> config = readJson(rs.getString("config"));
        return new ChannelAppConfig(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getString("account_key"),
                rs.getString("name"),
                rs.getString("app_id"),
                cipher.decrypt(rs.getBytes("secret_cipher")),
                cipher.decrypt(rs.getBytes("encrypt_key_cipher")),
                cipher.decrypt(rs.getBytes("verification_token_cipher")),
                rs.getString("public_base_url"),
                rs.getString("status"),
                bool(config.get("autoBind"), true),
                String.valueOf(config.getOrDefault("unboundPolicy", "guide")),
                bool(config.get("groupAuthRequired"), false),
                stringList(config.get("allowedGroupIds")),
                String.valueOf(config.getOrDefault("agentKey", "default")),
                rs.getObject("last_event_at", OffsetDateTime.class),
                rs.getObject("last_verified_at", OffsetDateTime.class),
                rs.getString("last_error"),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private void requireAdmin(TenantContext tenant) {
        if (tenant == null || (!tenant.hasRole("channel_admin") && !tenant.hasRole("tenant_admin")
                && !tenant.hasRole("tenant_owner"))) {
            throw ForgeException.forbidden("需要渠道管理员或租户管理员角色才能管理渠道配置");
        }
    }

    private void validateSecret(String label, String value, int min, int max) {
        if (value == null || value.isBlank()) {
            return;
        }
        String trimmed = value.trim();
        if (trimmed.length() < min || trimmed.length() > max || trimmed.contains(" ")) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                    label + " 长度需在 " + min + "-" + max + " 之间且不能包含空格");
        }
    }

    private void validateCallbackBase(String value) {
        if (value == null) {
            return;
        }
        boolean valid = value.startsWith("https://") || value.startsWith("http://localhost")
                || value.startsWith("http://127.0.0.1");
        if (!valid || value.endsWith("/")) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                    "回调地址前缀必须使用 HTTPS（本地可用 http://localhost），且不能以 / 结尾");
        }
    }

    private List<String> normalizeGroups(List<String> groups) {
        if (groups == null) {
            return List.of();
        }
        return groups.stream().map(String::trim).filter(value -> !value.isEmpty())
                .distinct().limit(100).toList();
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "渠道配置序列化失败", ex);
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
            log.warn("渠道配置 JSON 解析失败，使用默认值");
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    private boolean bool(Object value, boolean fallback) {
        return value instanceof Boolean bool ? bool : fallback;
    }

    private TenantContext systemTenant(UUID tenantId) {
        return new TenantContext(tenantId, null, null, java.util.Set.of(), java.util.Set.of(),
                com.forge.common.tenant.IsolationLevel.L0, null);
    }
}

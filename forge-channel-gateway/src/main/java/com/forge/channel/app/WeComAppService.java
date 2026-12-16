package com.forge.channel.app;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.config.ChannelProperties;
import com.forge.channel.config.WeComProperties;
import com.forge.channel.crypto.ChannelSecretCipher;
import com.forge.channel.db.ChannelJdbc;
import com.forge.channel.wecom.WeComApiClient;
import com.forge.channel.wecom.WeComCrypto;
import com.forge.channel.wecom.WeComMessageBuilder;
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
 * 企业微信自建应用配置：按租户保存 CorpID / AgentId / Secret / Token / EncodingAESKey。
 *
 * <p>Secret、Token、EncodingAESKey 使用 AES-256-GCM 加密落库；控制台只返回掩码与配置状态。
 * 与飞书共用 ch.channel_app 表（app_id=corpId、secret_cipher=secret、
 * encrypt_key_cipher=EncodingAESKey、verification_token_cipher=Token），AgentId 等放 config jsonb。
 */
@Service
public class WeComAppService implements WeComAppLookup {

    private static final Logger log = LoggerFactory.getLogger(WeComAppService.class);
    public static final String ACCOUNT_KEY = "wecom";
    private static final String CHANNEL_TYPE = "wecom";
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
    private final WeComProperties weComProperties;
    private final WeComApiClient apiClient;
    private final WeComMessageBuilder messageBuilder;
    private final ChannelAuditClient auditClient;
    private final ObjectMapper objectMapper;

    public WeComAppService(ChannelJdbc channelJdbc, ChannelSecretCipher cipher,
                           ChannelProperties properties, WeComProperties weComProperties,
                           WeComApiClient apiClient, WeComMessageBuilder messageBuilder,
                           ChannelAuditClient auditClient, ObjectMapper objectMapper) {
        this.channelJdbc = channelJdbc;
        this.cipher = cipher;
        this.properties = properties;
        this.weComProperties = weComProperties;
        this.apiClient = apiClient;
        this.messageBuilder = messageBuilder;
        this.auditClient = auditClient;
        this.objectMapper = objectMapper;
    }

    public Optional<WeComAppConfig> find(TenantContext tenant, String accountKey) {
        String key = accountKey == null || accountKey.isBlank() ? ACCOUNT_KEY : accountKey;
        return channelJdbc.read(tenant, jdbc -> find(jdbc, tenant.tenantId(), key));
    }

    public Optional<WeComAppConfig> find(TenantContext tenant) {
        return find(tenant, ACCOUNT_KEY);
    }

    @Override
    public Optional<WeComAppConfig> findById(TenantContext tenant, UUID appId) {
        List<WeComAppConfig> apps = channelJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id, tenant_id, account_key, name, app_id, secret_cipher,
                               encrypt_key_cipher, verification_token_cipher, public_base_url,
                               status, config::text AS config, last_event_at, last_verified_at,
                               last_error, updated_at
                          FROM ch.channel_app
                         WHERE tenant_id = ? AND id = ?
                        """, (rs, rowNum) -> map(rs), tenant.tenantId(), appId));
        return apps.stream().findFirst();
    }

    public WeComAppView get(TenantContext tenant) {
        return find(tenant).map(this::toView).orElseGet(() -> emptyView(tenant));
    }

    public WeComAppView save(TenantContext tenant, SaveWeComAppRequest request) {
        requireAdmin(tenant);
        String corpId = trimToNull(request.corpId());
        if (corpId == null) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "CorpID 不能为空");
        }
        validateSecret("Secret", request.secret(), 8, 128);
        validateSecret("回调 Token", request.token(), 3, 32);
        if (request.encodingAesKey() != null && !request.encodingAesKey().isBlank()
                && !WeComCrypto.validEncodingAesKey(request.encodingAesKey().trim())) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                    "EncodingAESKey 必须是 43 位 Base64 字符");
        }
        String publicBaseUrl = trimToNull(request.publicBaseUrl());
        validateCallbackBase(publicBaseUrl);

        WeComAppConfig existing = find(tenant).orElse(null);
        long agentId = request.agentId() == null
                ? (existing == null ? 0L : existing.agentId()) : request.agentId();
        if (agentId <= 0) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "AgentId 不能为空");
        }
        byte[] secretCipher = request.secret() == null || request.secret().isBlank()
                ? (existing == null ? null : cipher.encrypt(existing.secret()))
                : cipher.encrypt(request.secret().trim());
        byte[] aesKeyCipher = request.encodingAesKey() == null || request.encodingAesKey().isBlank()
                ? (existing == null ? null : cipher.encrypt(existing.encodingAesKey()))
                : cipher.encrypt(request.encodingAesKey().trim());
        byte[] tokenCipher = request.token() == null || request.token().isBlank()
                ? (existing == null ? null : cipher.encrypt(existing.token()))
                : cipher.encrypt(request.token().trim());

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("agentId", agentId);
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
        config.put("botName", request.botName() == null || request.botName().isBlank()
                ? (existing == null ? weComProperties.defaultBotName() : existing.botName())
                : request.botName().trim());
        config.put("welcomeText", request.welcomeText() == null
                ? (existing == null ? null : existing.welcomeText()) : trimToNull(request.welcomeText()));
        String configJson = writeJson(config);

        WeComAppConfig saved = channelJdbc.write(tenant, jdbc -> {
            if (existing == null) {
                UUID id = Uuid7.generate();
                jdbc.update("""
                        INSERT INTO ch.channel_app
                            (id, tenant_id, channel_type, account_key, name, app_id, secret_cipher,
                             encrypt_key_cipher, verification_token_cipher, public_base_url, status,
                             config, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'active', ?::jsonb, now(), now())
                        """, id, tenant.tenantId(), CHANNEL_TYPE, ACCOUNT_KEY,
                        trimToNull(request.name()) == null ? "企业微信自建应用" : request.name().trim(),
                        corpId, secretCipher, aesKeyCipher, tokenCipher, publicBaseUrl, configJson);
            } else {
                jdbc.update("""
                        UPDATE ch.channel_app
                           SET name = ?, app_id = ?, secret_cipher = ?, encrypt_key_cipher = ?,
                               verification_token_cipher = ?, public_base_url = ?,
                               config = ?::jsonb, updated_at = now()
                         WHERE tenant_id = ? AND channel_type = ? AND account_key = ?
                        """,
                        trimToNull(request.name()) == null ? existing.name() : request.name().trim(),
                        corpId, secretCipher, aesKeyCipher, tokenCipher, publicBaseUrl, configJson,
                        tenant.tenantId(), CHANNEL_TYPE, ACCOUNT_KEY);
            }
            return find(jdbc, tenant.tenantId(), ACCOUNT_KEY)
                    .orElseThrow(() -> ForgeException.internal(ErrorCodes.INTERNAL_ERROR,
                            "企业微信配置保存后读取失败", null));
        });
        auditClient.record(tenant, String.valueOf(tenant.userId()), "channel.account.update",
                "channel_account", saved.id().toString(),
                Map.of("channelType", CHANNEL_TYPE, "corpId", saved.corpId(),
                        "agentId", saved.agentId(), "status", saved.status(),
                        "hasSecret", saved.secret() != null,
                        "hasToken", saved.token() != null,
                        "hasEncodingAesKey", saved.encodingAesKey() != null));
        return toView(saved);
    }

    public ChannelStatusView status(TenantContext tenant) {
        requireAdmin(tenant);
        Optional<WeComAppConfig> app = find(tenant);
        if (app.isEmpty()) {
            return new ChannelStatusView("not_configured", false, false, callbackUrl(tenant),
                    null, null, null, checks(null, false));
        }
        WeComAppConfig config = app.get();
        return new ChannelStatusView(statusOf(config), config.hasInboundSecrets(), config.enabled(),
                callbackUrl(tenant, config), config.lastEventAt(), config.lastVerifiedAt(),
                config.lastError(), checks(config, false));
    }

    /** 连接自检：只读取 access_token 与应用信息，不发消息；结果写回状态与审计。 */
    public ChannelStatusView selfcheck(TenantContext tenant) {
        requireAdmin(tenant);
        WeComAppConfig config = find(tenant).orElseThrow(() -> new ForgeException(
                ErrorCodes.CHANNEL_APP_NOT_FOUND, HttpStatus.NOT_FOUND, "尚未配置企业微信应用"));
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
                Map.of("channelType", CHANNEL_TYPE, "checks", checks.size(), "failed", failed));
        WeComAppConfig refreshed = find(tenant).orElse(config);
        return new ChannelStatusView(statusOf(refreshed), refreshed.hasInboundSecrets(),
                refreshed.enabled(), callbackUrl(tenant, refreshed), refreshed.lastEventAt(),
                refreshed.lastVerifiedAt(), refreshed.lastError(), checks);
    }

    public TestSendResult testSend(TenantContext tenant, WeComTestSendRequest request) {
        requireAdmin(tenant);
        String toUser = trimToNull(request.toUser());
        String chatId = trimToNull(request.chatId());
        if (toUser == null && chatId == null) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "请填写 userid 或 chatid");
        }
        if (toUser != null && chatId != null) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                    "userid 与 chatid 只能填写一个");
        }
        WeComAppConfig config = find(tenant).orElseThrow(() -> new ForgeException(
                ErrorCodes.CHANNEL_APP_NOT_FOUND, HttpStatus.NOT_FOUND, "尚未配置企业微信应用"));
        if (!config.hasCredentials()) {
            throw new ForgeException(ErrorCodes.CHANNEL_CONFIG_INCOMPLETE, HttpStatus.CONFLICT,
                    "CorpID、AgentId 与 Secret 未配置完整，无法发送测试消息");
        }
        String type = chatId == null ? WeComApiClient.TO_USER : WeComApiClient.CHAT_ID;
        String receiveId = chatId == null ? toUser : chatId;
        String format = request.format() == null ? "text" : request.format();
        String text = trimToNull(request.text()) == null
                ? "Forge 渠道自检：这是一条测试消息。" : request.text().trim();
        long started = System.currentTimeMillis();
        try {
            String messageId = switch (format) {
                case "markdown" -> apiClient.sendMarkdown(config, type, receiveId, text);
                case "template_card" -> chatId != null
                        ? apiClient.sendMarkdown(config, type, receiveId, text)
                        : apiClient.sendTemplateCard(config, type, receiveId,
                        messageBuilder.noticeCard("Forge 渠道自检",
                                "企业微信配置已生效，可以开始接收问题。",
                                properties.consoleBaseUrl()));
                default -> apiClient.sendText(config, type, receiveId, text);
            };
            long latency = System.currentTimeMillis() - started;
            auditClient.record(tenant, String.valueOf(tenant.userId()), "channel.account.test",
                    "channel_account", config.id().toString(),
                    Map.of("channelType", CHANNEL_TYPE, "receiveIdType", type, "format", format,
                            "sent", true, "latencyMs", latency));
            String effectiveFormat = "template_card".equals(format) && chatId != null
                    ? "markdown" : format;
            return new TestSendResult(true, type, messageId, latency, null,
                    effectiveFormat.equals(format) ? null : "群聊不支持模板卡片，已降级为 markdown 发送",
                    OffsetDateTime.now(ZoneOffset.UTC));
        } catch (WeComApiClient.WeComApiException ex) {
            long latency = System.currentTimeMillis() - started;
            auditClient.record(tenant, String.valueOf(tenant.userId()), "channel.account.test",
                    "channel_account", config.id().toString(), "error",
                    "WECOM_API_" + ex.code(),
                    Map.of("channelType", CHANNEL_TYPE, "receiveIdType", type,
                            "sent", false, "latencyMs", latency));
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

    private List<ChannelStatusView.Check> checks(WeComAppConfig config, boolean deep) {
        List<ChannelStatusView.Check> checks = new ArrayList<>();
        checks.add(check("encryption_key", "凭据加密密钥", cipher.available(),
                cipher.available() ? "已配置" : "缺少 FORGE_CHANNEL_ENCRYPTION_KEY，无法保存/读取凭据"));
        boolean configured = config != null && config.hasCredentials();
        checks.add(check("credentials", "CorpID / AgentId / Secret", configured,
                configured ? "已配置" : "未配置，渠道入站与出站均停用"));
        boolean inbound = config != null && config.hasInboundSecrets();
        checks.add(check("inbound_secrets", "Token / EncodingAESKey", inbound,
                inbound ? "已配置，可验签与解密" : "未配置完整，企业微信回调将被拒绝"));
        boolean enabled = config != null && config.enabled();
        checks.add(check("enabled", "渠道状态", enabled, enabled ? "已启用" : "未启用或未保存配置"));
        String base = config == null ? properties.publicBaseUrl() : config.publicBaseUrl();
        if (base == null || base.isBlank()) {
            base = properties.publicBaseUrl();
        }
        boolean https = base.startsWith("https://")
                || base.startsWith("http://localhost") || base.startsWith("http://127.0.0.1");
        checks.add(check("callback_url", "回调地址", https,
                https ? base + "（本地 http 仅用于开发）" : "公网回调必须使用 HTTPS"));
        if (!deep) {
            checks.add(new ChannelStatusView.Check("wecom_api", "企业微信接口连通性",
                    "unknown", "点击「连接自检」读取 access_token 与应用信息"));
        } else if (config == null || !config.hasCredentials()) {
            checks.add(new ChannelStatusView.Check("wecom_api", "企业微信接口连通性",
                    "fail", "缺少 CorpID / AgentId / Secret"));
        } else {
            try {
                apiClient.accessToken(config);
                apiClient.agentName(config);
                checks.add(new ChannelStatusView.Check("wecom_api", "企业微信接口连通性",
                        "pass", "access_token 与应用信息读取成功"));
            } catch (RuntimeException ex) {
                checks.add(new ChannelStatusView.Check("wecom_api", "企业微信接口连通性",
                        "fail", "企业微信接口调用失败：" + ex.getMessage()));
            }
        }
        return checks;
    }

    private ChannelStatusView.Check check(String key, String label, boolean pass, String detail) {
        return new ChannelStatusView.Check(key, label, pass ? "pass" : "fail", detail);
    }

    private String statusOf(WeComAppConfig config) {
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
                + "/channels/wecom/" + tenant.tenantId() + "/" + ACCOUNT_KEY + "/events";
    }

    private String callbackUrl(TenantContext tenant, WeComAppConfig config) {
        return config.callbackUrl(properties.publicBaseUrl());
    }

    private WeComAppView emptyView(TenantContext tenant) {
        return new WeComAppView(ACCOUNT_KEY, "企业微信自建应用", null, null, "not_configured",
                false, false, false, false, false, null, null, null, callbackUrl(tenant),
                properties.publicBaseUrl(), cipher.available(), true, "guide", false, List.of(),
                "default", weComProperties.defaultBotName(), null, null, null, null, null);
    }

    private WeComAppView toView(WeComAppConfig config) {
        return new WeComAppView(config.accountKey(), config.name(), config.corpId(),
                config.agentId() > 0 ? config.agentId() : null, statusOf(config),
                config.hasInboundSecrets(), config.enabled(),
                config.secret() != null, config.token() != null, config.encodingAesKey() != null,
                ChannelSecretCipher.mask(config.secret()),
                ChannelSecretCipher.mask(config.token()),
                ChannelSecretCipher.mask(config.encodingAesKey()),
                config.callbackUrl(properties.publicBaseUrl()), config.publicBaseUrl(),
                cipher.available(), config.autoBind(), config.unboundPolicy(),
                config.groupAuthRequired(), config.allowedGroupIds(), config.agentKey(),
                config.botName(), config.welcomeText(),
                config.lastEventAt(), config.lastVerifiedAt(), config.lastError(), config.updatedAt());
    }

    private Optional<WeComAppConfig> find(JdbcTemplate jdbc, UUID tenantId, String accountKey) {
        List<WeComAppConfig> rows = jdbc.query(SELECT, (rs, rowNum) -> map(rs),
                tenantId, CHANNEL_TYPE, accountKey);
        return rows.stream().findFirst();
    }

    private WeComAppConfig map(ResultSet rs) throws SQLException {
        Map<String, Object> config = readJson(rs.getString("config"));
        return new WeComAppConfig(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getString("account_key"),
                rs.getString("name"),
                rs.getString("app_id"),
                longValue(config.get("agentId")),
                cipher.decrypt(rs.getBytes("secret_cipher")),
                cipher.decrypt(rs.getBytes("verification_token_cipher")),
                cipher.decrypt(rs.getBytes("encrypt_key_cipher")),
                rs.getString("public_base_url"),
                rs.getString("status"),
                bool(config.get("autoBind"), true),
                String.valueOf(config.getOrDefault("unboundPolicy", "guide")),
                bool(config.get("groupAuthRequired"), false),
                stringList(config.get("allowedGroupIds")),
                String.valueOf(config.getOrDefault("agentKey", "default")),
                String.valueOf(config.getOrDefault("botName", weComProperties.defaultBotName())),
                config.get("welcomeText") == null ? null : String.valueOf(config.get("welcomeText")),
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
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "企业微信配置序列化失败", ex);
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
            log.warn("企业微信配置 JSON 解析失败，使用默认值");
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

    private long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return value == null ? 0L : Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private TenantContext systemTenant(UUID tenantId) {
        return new TenantContext(tenantId, null, null, java.util.Set.of(), java.util.Set.of(),
                com.forge.common.tenant.IsolationLevel.L0, null);
    }
}

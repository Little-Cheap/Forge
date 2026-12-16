package com.forge.channel.app;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 解密后的企业微信应用配置，只在渠道网关内存中使用，禁止序列化返回控制台。
 *
 * <p>表字段复用说明：app_id 存 corpId、secret_cipher 存应用 Secret、
 * encrypt_key_cipher 存 EncodingAESKey、verification_token_cipher 存回调 Token，
 * AgentId 等其余配置放 config jsonb。
 */
public record WeComAppConfig(
        UUID id,
        UUID tenantId,
        String accountKey,
        String name,
        String corpId,
        long agentId,
        String secret,
        String token,
        String encodingAesKey,
        String publicBaseUrl,
        String status,
        boolean autoBind,
        String unboundPolicy,
        boolean groupAuthRequired,
        List<String> allowedGroupIds,
        String agentKey,
        String botName,
        String welcomeText,
        OffsetDateTime lastEventAt,
        OffsetDateTime lastVerifiedAt,
        String lastError,
        OffsetDateTime updatedAt) {

    public boolean enabled() {
        return "active".equals(status);
    }

    public boolean hasCredentials() {
        return notBlank(corpId) && agentId > 0 && notBlank(secret);
    }

    public boolean hasInboundSecrets() {
        return hasCredentials() && notBlank(token) && notBlank(encodingAesKey);
    }

    public boolean ready() {
        return enabled() && hasInboundSecrets();
    }

    public String callbackUrl(String publicBase) {
        String base = notBlank(publicBaseUrl) ? publicBaseUrl : publicBase;
        String normalized = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return normalized + "/channels/wecom/" + tenantId + "/" + accountKey + "/events";
    }

    public boolean groupAllowed(String chatId) {
        return allowedGroupIds == null || allowedGroupIds.isEmpty() || allowedGroupIds.contains(chatId);
    }

    public String effectiveBotName(String fallback) {
        return notBlank(botName) ? botName : fallback;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}

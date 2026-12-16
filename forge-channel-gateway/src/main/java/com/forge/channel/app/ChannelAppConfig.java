package com.forge.channel.app;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 解密后的飞书应用配置，只在渠道网关内存中使用，禁止序列化返回控制台。
 */
public record ChannelAppConfig(
        UUID id,
        UUID tenantId,
        String accountKey,
        String name,
        String appId,
        String appSecret,
        String encryptKey,
        String verificationToken,
        String publicBaseUrl,
        String status,
        boolean autoBind,
        String unboundPolicy,
        boolean groupAuthRequired,
        List<String> allowedGroupIds,
        String agentKey,
        OffsetDateTime lastEventAt,
        OffsetDateTime lastVerifiedAt,
        String lastError,
        OffsetDateTime updatedAt) {

    public boolean enabled() {
        return "active".equals(status);
    }

    public boolean hasCredentials() {
        return notBlank(appId) && notBlank(appSecret);
    }

    public boolean hasInboundSecrets() {
        return hasCredentials() && notBlank(encryptKey) && notBlank(verificationToken);
    }

    public boolean ready() {
        return enabled() && hasInboundSecrets();
    }

    public String callbackUrl(String publicBase) {
        String base = notBlank(publicBaseUrl) ? publicBaseUrl : publicBase;
        String normalized = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return normalized + "/channels/feishu/" + tenantId + "/" + accountKey + "/events";
    }

    public boolean groupAllowed(String chatId) {
        return allowedGroupIds == null || allowedGroupIds.isEmpty() || allowedGroupIds.contains(chatId);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}

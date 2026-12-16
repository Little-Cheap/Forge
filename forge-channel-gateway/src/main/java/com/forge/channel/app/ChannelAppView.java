package com.forge.channel.app;

import java.time.OffsetDateTime;
import java.util.List;

/** 控制台渠道配置视图。密钥只返回是否存在与掩码，永远不返回明文。 */
public record ChannelAppView(
        String accountKey,
        String name,
        String appId,
        String status,
        boolean configured,
        boolean enabled,
        boolean appSecretConfigured,
        boolean encryptKeyConfigured,
        boolean verificationTokenConfigured,
        String appSecretMasked,
        String encryptKeyMasked,
        String verificationTokenMasked,
        String callbackUrl,
        String publicBaseUrl,
        boolean encryptionKeyReady,
        boolean autoBind,
        String unboundPolicy,
        boolean groupAuthRequired,
        List<String> allowedGroupIds,
        String agentKey,
        OffsetDateTime lastEventAt,
        OffsetDateTime lastVerifiedAt,
        String lastError,
        OffsetDateTime updatedAt) {
}

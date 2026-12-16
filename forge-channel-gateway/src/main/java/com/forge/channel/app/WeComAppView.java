package com.forge.channel.app;

import java.time.OffsetDateTime;
import java.util.List;

/** 控制台企业微信配置视图。Secret / Token / EncodingAESKey 只返回是否存在与掩码。 */
public record WeComAppView(
        String accountKey,
        String name,
        String corpId,
        Long agentId,
        String status,
        boolean configured,
        boolean enabled,
        boolean secretConfigured,
        boolean tokenConfigured,
        boolean encodingAesKeyConfigured,
        String secretMasked,
        String tokenMasked,
        String encodingAesKeyMasked,
        String callbackUrl,
        String publicBaseUrl,
        boolean encryptionKeyReady,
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
}

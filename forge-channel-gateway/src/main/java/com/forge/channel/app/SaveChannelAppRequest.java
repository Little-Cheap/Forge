package com.forge.channel.app;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 保存飞书自建应用配置。secret 类字段留空表示保持原值，
 * 便于只改 App ID 或策略时不必重新录入密钥。
 */
public record SaveChannelAppRequest(
        @Size(max = 64, message = "应用名称不能超过 64 字") String name,
        @Pattern(regexp = "^cli_[A-Za-z0-9]{6,64}$", message = "App ID 必须以 cli_ 开头且为 6-64 位字母数字")
        String appId,
        @Size(max = 256, message = "App Secret 长度不合法") String appSecret,
        @Size(max = 256, message = "Encrypt Key 长度不合法") String encryptKey,
        @Size(max = 256, message = "Verification Token 长度不合法") String verificationToken,
        @Size(max = 300, message = "回调地址前缀不能超过 300 字") String publicBaseUrl,
        Boolean autoBind,
        @Pattern(regexp = "guide|public_only|open", message = "未绑定策略只支持 guide/public_only/open")
        String unboundPolicy,
        Boolean groupAuthRequired,
        @Size(max = 100, message = "允许的群最多 100 个") List<String> allowedGroupIds,
        @Size(max = 64, message = "Agent Key 不能超过 64 字") String agentKey) {
}

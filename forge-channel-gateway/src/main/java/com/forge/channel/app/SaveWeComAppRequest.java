package com.forge.channel.app;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 保存企业微信自建应用配置。secret / token / encodingAESKey 留空表示保持原值，
 * 便于只改 AgentId 或策略时不必重新录入密钥。
 */
public record SaveWeComAppRequest(
        @Size(max = 64, message = "应用名称不能超过 64 字") String name,
        @Pattern(regexp = "^[A-Za-z0-9_-]{6,64}$", message = "CorpID 只能是 6-64 位字母数字、下划线或短横线")
        String corpId,
        @Min(value = 1, message = "AgentId 必须大于 0")
        @Max(value = 2147483647L, message = "AgentId 超出范围")
        Long agentId,
        @Size(max = 256, message = "Secret 长度不合法") String secret,
        @Size(max = 32, message = "回调 Token 不能超过 32 字") String token,
        @Size(min = 43, max = 43, message = "EncodingAESKey 必须是 43 位")
        @Pattern(regexp = "^[A-Za-z0-9+/]{43}$", message = "EncodingAESKey 只能是 43 位 Base64 字符")
        String encodingAesKey,
        @Size(max = 300, message = "回调地址前缀不能超过 300 字") String publicBaseUrl,
        Boolean autoBind,
        @Pattern(regexp = "guide|public_only|open", message = "未绑定策略只支持 guide/public_only/open")
        String unboundPolicy,
        Boolean groupAuthRequired,
        @Size(max = 100, message = "允许的群最多 100 个") List<String> allowedGroupIds,
        @Size(max = 64, message = "Agent Key 不能超过 64 字") String agentKey,
        @Size(max = 64, message = "机器人名称不能超过 64 字") String botName,
        @Size(max = 300, message = "欢迎语不能超过 300 字") String welcomeText) {
}

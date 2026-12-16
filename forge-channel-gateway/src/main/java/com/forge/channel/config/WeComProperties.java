package com.forge.channel.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 企业微信渠道参数。企业密钥（secret / token / EncodingAESKey）按租户加密存库，
 * 这里只放可以随环境变化的接口地址与重试策略。
 */
@ConfigurationProperties(prefix = "forge.channel.wecom")
@Validated
public record WeComProperties(
        @DefaultValue("https://qyapi.weixin.qq.com") @NotBlank String apiBaseUrl,
        @DefaultValue("1") @Min(1) int outboundMaxAttempts,
        @DefaultValue("1000,5000,30000") @NotBlank String outboundBackoffMs,
        @DefaultValue("Forge助手") @NotBlank String defaultBotName) {

    /** 第 attempt 次（从 1 开始）失败后的等待毫秒数；超出配置长度时沿用最后一个值。 */
    public long backoffMillis(int attempt) {
        String[] parts = outboundBackoffMs.split(",");
        int index = Math.min(Math.max(attempt, 1), parts.length) - 1;
        try {
            return Math.max(Long.parseLong(parts[index].strip()), 0L);
        } catch (NumberFormatException ex) {
            return 1000L;
        }
    }
}

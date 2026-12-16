package com.forge.channel.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** 飞书渠道网关参数。真实凭据按租户加密存库，不放在配置文件里。 */
@ConfigurationProperties(prefix = "forge.channel")
@Validated
public record ChannelProperties(
        @DefaultValue("http://localhost:8084") @NotBlank String publicBaseUrl,
        @DefaultValue("http://localhost:5173") @NotBlank String consoleBaseUrl,
        @DefaultValue("local-dev-only-change-me") String encryptionKey,
        @DefaultValue("https://open.feishu.cn") @NotBlank String feishuApiBaseUrl,
        @DefaultValue("1048576") @Min(1024) int callbackMaxBodyBytes,
        @DefaultValue("300") @Min(30) int signatureToleranceSeconds,
        @DefaultValue("http://localhost:8082") @NotBlank String runtimeBaseUrl,
        @DefaultValue("http://localhost:8081") @NotBlank String apiBaseUrl,
        @DefaultValue("60000") @Min(1000) long runtimeTimeoutMs,
        @DefaultValue("3000") @Min(100) long apiTimeoutMs,
        @DefaultValue("3") @Min(1) int outboundMaxAttempts) {
}

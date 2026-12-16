package com.forge.runtime.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** 运行时把工单状态变化推送给渠道网关（飞书卡片通知）。 */
@ConfigurationProperties(prefix = "forge.channel-gateway")
@Validated
public record ChannelGatewayProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("http://localhost:8084") @NotBlank String baseUrl,
        @DefaultValue("2000") long timeoutMs) {
}

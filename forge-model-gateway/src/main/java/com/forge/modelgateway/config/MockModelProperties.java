package com.forge.modelgateway.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Mock 模型配置（M0 离线联调用）。真实供应商路由在 M2 接入，届时由 cp.model_route 下发。
 */
@ConfigurationProperties(prefix = "forge.mock")
@Validated
public class MockModelProperties {

    private final boolean enabled;
    private final long delayMs;
    private final double errorRate;
    private final String reply;
    private final List<String> aliases;

    public MockModelProperties(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("0") long delayMs,
            @DefaultValue("0.0") @DecimalMin("0.0") @DecimalMax("1.0") double errorRate,
            @DefaultValue("这是 Forge Mock 模型的固定回复，用于本地离线联调。") @NotBlank String reply,
            @DefaultValue({"forge-standard", "forge-economy", "forge-reasoning", "forge-embedding"})
            List<String> aliases) {
        this.enabled = enabled;
        this.delayMs = delayMs;
        this.errorRate = errorRate;
        this.reply = reply;
        this.aliases = aliases;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public long getDelayMs() {
        return delayMs;
    }

    public double getErrorRate() {
        return errorRate;
    }

    public String getReply() {
        return reply;
    }

    public List<String> getAliases() {
        return aliases;
    }
}

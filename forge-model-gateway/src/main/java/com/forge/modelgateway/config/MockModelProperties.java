package com.forge.modelgateway.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Mock 模型配置（M0 离线联调用）。真实供应商路由在 M2 接入，届时由 cp.model_route 下发。
 *
 * <p>tool-plan 用于离线验证 Agent 的工具调用循环：Mock 按「对话中已出现的 assistant tool_calls 轮数」
 * 依次返回计划中的调用，计划用完后返回最终答复。工具名支持全名（mcp.server.tool）或工具末段名
 * （echo），后者便于在 curl/verify 脚本中避免动态 serverKey。
 */
@ConfigurationProperties(prefix = "forge.mock")
@Validated
public class MockModelProperties {

    private final boolean enabled;
    private final long delayMs;
    private final double errorRate;
    private final String reply;
    private final List<String> aliases;
    private final List<ToolStep> toolPlan;

    public MockModelProperties(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("0") long delayMs,
            @DefaultValue("0.0") @DecimalMin("0.0") @DecimalMax("1.0") double errorRate,
            @DefaultValue("这是 Forge Mock 模型的固定回复，用于本地离线联调。") @NotBlank String reply,
            @DefaultValue({"forge-standard", "forge-economy", "forge-reasoning", "forge-embedding"})
            List<String> aliases,
            @DefaultValue List<ToolStep> toolPlan) {
        this.enabled = enabled;
        this.delayMs = delayMs;
        this.errorRate = errorRate;
        this.reply = reply;
        this.aliases = aliases;
        this.toolPlan = toolPlan;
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

    public List<ToolStep> getToolPlan() {
        return toolPlan;
    }

    /** 单条 Mock 工具调用计划。 */
    public record ToolStep(String tool, Map<String, Object> arguments) {

        public ToolStep {
            arguments = arguments == null ? Map.of() : arguments;
        }
    }
}

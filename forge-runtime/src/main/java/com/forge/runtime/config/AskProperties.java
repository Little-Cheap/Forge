package com.forge.runtime.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** 问答运行时参数。演示 Agent 身份来自配置，避免伪造 cp.agent 数据。 */
@ConfigurationProperties(prefix = "forge.ask")
@Validated
public record AskProperties(
        @DefaultValue("018f0000-0000-7000-8000-000000000201") @NotNull UUID agentId,
        @DefaultValue("018f0000-0000-7000-8000-000000000202") @NotNull UUID agentVersionId,
        @DefaultValue("forge-standard") @NotBlank String modelAlias,
        @DefaultValue("6") @Min(0) @Max(20) int historyMessages,
        @DefaultValue("90") @Min(5) @Max(300) int timeoutSeconds,
        @DefaultValue("0.55") @DecimalMin("0.0") @DecimalMax("1.0") double highConfidence,
        @DefaultValue("0.30") @DecimalMin("0.0") @DecimalMax("1.0") double mediumConfidence,
        @DefaultValue("6") @Min(1) @Max(20) int maxCitations,
        @DefaultValue("4000") @Min(1) @Max(20000) int maxQuestionChars) {
}

package com.forge.runtime.run;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** P4 运行编排参数：并发、配额、重试、超时与工具循环上限。 */
@ConfigurationProperties(prefix = "forge.run")
@Validated
public record RunProperties(
        @DefaultValue("http://localhost:8081") @NotBlank String apiBaseUrl,
        @DefaultValue("2000") @Min(200) int catalogTimeoutMs,
        @DefaultValue("60000") @Min(5000) int modelTimeoutMs,
        @DefaultValue("4") @Min(1) @Max(64) int corePoolSize,
        @DefaultValue("8") @Min(1) @Max(128) int maxPoolSize,
        @DefaultValue("50") @Min(0) @Max(10000) int queueCapacity,
        @DefaultValue("2") @Min(1) @Max(64) int maxConcurrentPerTenant,
        @DefaultValue("100") @Min(1) int maxRunsPerDay,
        @DefaultValue("3") @Min(1) @Max(10) int maxAttempts,
        @DefaultValue("2") @Min(1) @Max(5) int stepAttempts,
        /** Agent 未显式配置时，允许的模型工具循环轮次上限。 */
        @DefaultValue("12") @Min(1) @Max(50) int maxTurns,
        /** Agent 未显式配置时，单次运行允许的工具调用次数上限。 */
        @DefaultValue("20") @Min(1) @Max(200) int maxToolCallsPerRun,
        /** 关闭后模型侧工具循环不启用，退回「预声明工具调用 + 单次模型补全」的旧行为。 */
        @DefaultValue("true") boolean toolLoopEnabled) {
}

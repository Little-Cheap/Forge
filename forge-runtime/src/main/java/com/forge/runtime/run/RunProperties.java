package com.forge.runtime.run;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** P4 运行编排参数：并发、配额、重试与超时。 */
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
        @DefaultValue("2") @Min(1) @Max(5) int stepAttempts) {
}

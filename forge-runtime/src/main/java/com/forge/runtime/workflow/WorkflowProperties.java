package com.forge.runtime.workflow;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** P5 跨系统编排运行时参数：定义拉取、重试退避、轮询与定时调度。 */
@ConfigurationProperties(prefix = "forge.workflow")
@Validated
public record WorkflowProperties(
        @DefaultValue("http://localhost:8081") @NotBlank String apiBaseUrl,
        @DefaultValue("3000") @Min(200) int catalogTimeoutMs,
        @DefaultValue("5") @Min(1) @Max(20) int maxAttempts,
        @DefaultValue("200") @Min(10) @Max(5000) long retryBackoffMs,
        @DefaultValue("500") @Min(50) @Max(5000) long agentPollMs,
        @DefaultValue("200") @Min(10) @Max(2000) int maxStepVisits,
        @DefaultValue Scheduler scheduler) {

    public record Scheduler(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("018f0000-0000-7000-8000-000000000001") List<UUID> tenantIds,
            @DefaultValue("30000") @Min(1000) long tickMs) {
    }
}

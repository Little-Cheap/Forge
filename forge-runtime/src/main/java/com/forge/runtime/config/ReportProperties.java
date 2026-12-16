package com.forge.runtime.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * P2 报表与看板配置。
 *
 * <p>定时任务按租户逐个执行：运行时不跨租户扫描报表表，也不使用 BYPASSRLS 角色。
 * 需要新增租户时，把租户 ID 加入 {@code forge.report.scheduler.tenant-ids}
 * 或由外部调度器调用 {@code POST /internal/v1/reports/schedules:run-due}。
 */
@ConfigurationProperties(prefix = "forge.report")
@Validated
public record ReportProperties(
        @DefaultValue("Asia/Shanghai") @NotBlank String timezone,
        @DefaultValue("7") @Min(1) int defaultDays,
        @DefaultValue("366") @Min(1) int maxDays,
        @DefaultValue("200") @Min(1) int maxPageSize,
        @DefaultValue("20000") @Min(1) int maxExportRows,
        @DefaultValue("http://localhost:5173") @NotBlank String consoleBaseUrl,
        @DefaultValue("http://localhost:8084") @NotBlank String channelGatewayBaseUrl,
        @DefaultValue("3000") @Min(100) long channelTimeoutMs,
        @DefaultValue Scheduler scheduler) {

    public record Scheduler(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("018f0000-0000-7000-8000-000000000001") List<UUID> tenantIds,
            @DefaultValue("30000") @Min(5000) long tickMs,
            @DefaultValue("3") @Min(1) int maxAttempts,
            @DefaultValue("60,300,900") List<Integer> retryBackoffSeconds) {
    }
}

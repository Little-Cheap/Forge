package com.forge.runtime.report;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * 定时报表的创建/更新请求。params 只保留筛选条件，时间范围由周期自动推导，
 * 避免「日报绑定了固定日期」导致每天重复推送同一段历史数据。
 */
public record ReportScheduleRequest(
        @NotBlank(message = "名称不能为空") String name,
        @NotBlank(message = "报表模板不能为空") String templateKey,
        String channel,
        String status,
        String priority,
        String source,
        String type,
        @NotBlank(message = "频率不能为空") String frequency,
        @Min(1) @Max(7) Integer dayOfWeek,
        @NotNull(message = "执行小时不能为空") @Min(0) @Max(23) Integer hourOfDay,
        String timezone,
        @NotNull(message = "接收人不能为空") List<ReportRecipient> recipients,
        Boolean enabled) {
}

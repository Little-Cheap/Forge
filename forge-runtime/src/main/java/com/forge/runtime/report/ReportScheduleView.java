package com.forge.runtime.report;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

public record ReportScheduleView(
        String id,
        String name,
        String templateKey,
        String templateName,
        Map<String, String> params,
        String frequency,
        Integer dayOfWeek,
        int hourOfDay,
        String timezone,
        List<ReportRecipient> recipients,
        boolean enabled,
        OffsetDateTime nextRunAt,
        OffsetDateTime lastRunAt,
        String lastStatus,
        String lastError,
        String createdBy,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}

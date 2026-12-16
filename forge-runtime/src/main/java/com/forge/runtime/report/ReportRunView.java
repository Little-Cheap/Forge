package com.forge.runtime.report;

import java.time.OffsetDateTime;
import java.util.Map;

public record ReportRunView(
        String id,
        String scheduleId,
        String templateKey,
        String templateName,
        Map<String, String> params,
        OffsetDateTime periodStart,
        OffsetDateTime periodEnd,
        String status,
        int attempt,
        int maxAttempts,
        OffsetDateTime nextRetryAt,
        Integer rowCount,
        Map<String, Object> summary,
        String error,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt,
        OffsetDateTime createdAt) {
}

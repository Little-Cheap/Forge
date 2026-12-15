package com.forge.contracts.event;

import java.time.Instant;
import java.util.Map;

/** 领域/运行时事件信封，见 docs/architecture/08-data-model-api.md 第 9.1 节。 */
public record EventEnvelope(
        String eventId,
        long seq,
        String runId,
        String sessionId,
        String tenantId,
        String type,
        Instant ts,
        Map<String, Object> data,
        String traceId,
        String schemaVersion) {
}

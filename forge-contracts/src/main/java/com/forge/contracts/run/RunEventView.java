package com.forge.contracts.run;

import java.time.OffsetDateTime;
import java.util.Map;

/** 持久化事件，按 seq 严格递增，可用于回放与追踪。 */
public record RunEventView(
        String id,
        Long seq,
        String type,
        Map<String, Object> payload,
        OffsetDateTime createdAt) {
}

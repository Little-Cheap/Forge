package com.forge.contracts.audit;

import java.time.OffsetDateTime;
import java.util.Map;

/** 审计查询结果。detail 只含摘要与元数据，不含正文、令牌与密钥。 */
public record AuditLogView(
        String id,
        long seq,
        OffsetDateTime occurredAt,
        String actorType,
        String actorId,
        String actorName,
        String onBehalfOf,
        String action,
        String resourceType,
        String resourceId,
        String result,
        String reason,
        String ip,
        String userAgent,
        String requestId,
        String traceId,
        Map<String, Object> detail,
        String prevHash,
        String hash) {
}

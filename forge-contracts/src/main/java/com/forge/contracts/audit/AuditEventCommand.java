package com.forge.contracts.audit;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * 内部批量审计写入契约（POST /internal/v1/audit/events）。
 * 其他服务不自建 audit schema，统一走该接口。
 */
public record AuditEventCommand(
        @NotNull UUID tenantId,
        OffsetDateTime occurredAt,
        @NotBlank String actorType,
        @NotBlank String actorId,
        String actorName,
        String onBehalfOf,
        @NotBlank String action,
        @NotBlank String resourceType,
        String resourceId,
        @NotBlank String result,
        String reason,
        String ip,
        String userAgent,
        String requestId,
        String traceId,
        String beforeDigest,
        String afterDigest,
        Map<String, Object> detail) {
}

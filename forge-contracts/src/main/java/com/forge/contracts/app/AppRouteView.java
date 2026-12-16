package com.forge.contracts.app;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 应用访问路由：每个应用每个环境最多一条，active 表示当前接管流量。 */
public record AppRouteView(
        UUID id,
        UUID appId,
        UUID deploymentId,
        String environment,
        String path,
        String accessUrl,
        String status,
        OffsetDateTime updatedAt) {
}

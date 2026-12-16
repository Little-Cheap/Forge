package com.forge.contracts.app;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * 部署记录。status 语义：
 * pending/deploying 进行中；active 已接管流量；rendered 只生成清单未下发；
 * failed 失败（failureReason 必填）；superseded 被新版本替换但保留用于回滚；rolled_back 已回滚。
 */
public record AppDeploymentView(
        UUID id,
        UUID appId,
        UUID appVersionId,
        int version,
        String environment,
        String driver,
        String status,
        String unitRef,
        String accessUrl,
        Map<String, Object> health,
        Map<String, Object> runtime,
        String failureReason,
        UUID previousId,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}

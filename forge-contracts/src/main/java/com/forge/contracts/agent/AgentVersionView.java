package com.forge.contracts.agent;

import java.time.OffsetDateTime;
import java.util.Map;

/** Agent 不可变版本：spec 为完整声明式定义，发布后不可修改。 */
public record AgentVersionView(
        String id,
        String agentId,
        Integer version,
        String status,
        Map<String, Object> spec,
        String changelog,
        String createdBy,
        OffsetDateTime createdAt,
        OffsetDateTime publishedAt) {
}

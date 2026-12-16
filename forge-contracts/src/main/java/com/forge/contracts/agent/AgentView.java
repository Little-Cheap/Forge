package com.forge.contracts.agent;

import java.time.OffsetDateTime;
import java.util.List;

/** Agent 列表/详情视图：只暴露配置摘要，不返回提示词正文。 */
public record AgentView(
        String id,
        String key,
        String name,
        String description,
        String status,
        String visibility,
        String templateKey,
        String modelAlias,
        Integer currentVersion,
        String currentVersionStatus,
        String ownerId,
        List<String> tools,
        List<String> knowledgeBases,
        Integer maxTurns,
        Integer timeoutSeconds,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}

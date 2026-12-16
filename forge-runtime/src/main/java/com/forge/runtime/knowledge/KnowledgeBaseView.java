package com.forge.runtime.knowledge;

import java.time.OffsetDateTime;

/** 知识库列表/详情视图。 */
public record KnowledgeBaseView(
        String id,
        String key,
        String name,
        String description,
        String visibility,
        String status,
        long docCount,
        long chunkCount,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}

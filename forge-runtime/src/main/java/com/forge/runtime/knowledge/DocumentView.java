package com.forge.runtime.knowledge;

import java.time.OffsetDateTime;

/** 文档视图。content 不回传，避免列表接口携带大文本。 */
public record DocumentView(
        String id,
        String kbId,
        String title,
        String sourceType,
        String sourceUri,
        int version,
        String status,
        int chunkCount,
        int tokenCount,
        long contentLength,
        String error,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}

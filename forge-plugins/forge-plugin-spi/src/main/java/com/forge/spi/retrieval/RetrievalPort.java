package com.forge.spi.retrieval;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 检索 SPI：ACL 过滤必须在排序前完成，不能先召回再隐藏。 */
public interface RetrievalPort {

    List<RetrievedChunk> retrieve(RetrievalQuery query);

    record RetrievalQuery(
            UUID tenantId,
            List<UUID> knowledgeBaseIds,
            String query,
            int topK,
            Set<String> subjectDepartments,
            UUID subjectId,
            Map<String, Object> filters) {
    }

    record RetrievedChunk(
            UUID chunkId,
            UUID documentId,
            String content,
            double score,
            Map<String, Object> metadata) {
    }
}

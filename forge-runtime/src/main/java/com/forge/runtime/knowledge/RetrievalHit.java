package com.forge.runtime.knowledge;

/** 检索命中：分数为余弦相似度（1 - 余弦距离），保留 4 位小数。 */
public record RetrievalHit(
        int index,
        String chunkId,
        String documentId,
        String documentTitle,
        String kbId,
        String kbName,
        int seq,
        String content,
        double score) {
}

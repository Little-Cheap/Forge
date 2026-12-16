package com.forge.runtime.knowledge;

import java.util.List;

/** 检索调试结果，可直接用于问答引用展示。 */
public record RetrievalResponse(String query, List<RetrievalHit> hits, double topScore) {
}

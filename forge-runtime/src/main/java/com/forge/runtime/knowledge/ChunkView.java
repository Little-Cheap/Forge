package com.forge.runtime.knowledge;

/** 分块预览视图。 */
public record ChunkView(String id, int seq, String content, int tokenCount) {
}

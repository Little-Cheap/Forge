package com.forge.runtime.knowledge;

import java.util.List;

/** 文档详情：基础信息 + 分块预览。 */
public record DocumentDetailView(DocumentView document, List<ChunkView> chunks) {
}

package com.forge.runtime.ask;

/** 答案引用。snippet 为用于展示的片段，不返回整块全文。 */
public record Citation(
        int index,
        String chunkId,
        String documentId,
        String documentTitle,
        String kbId,
        String kbName,
        int seq,
        String snippet,
        double score) {
}

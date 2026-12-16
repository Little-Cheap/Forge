package com.forge.runtime.ask;

import java.util.List;

/** 非流式问答结果。 */
public record AskAnswer(
        String messageId,
        String sessionId,
        String answer,
        List<Citation> citations,
        String confidence,
        boolean fallback,
        boolean mock,
        String model,
        int latencyMs,
        Usage usage) {

    public record Usage(long inputTokens, long outputTokens, boolean estimated) {
    }
}

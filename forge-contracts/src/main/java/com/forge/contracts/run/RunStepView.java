package com.forge.contracts.run;

import java.time.OffsetDateTime;

/** Turn 内原子步骤：模型调用、知识检索、委派或汇总。 */
public record RunStepView(
        String id,
        Integer turnSeq,
        Integer seq,
        String stepKey,
        String type,
        String agentId,
        String agentName,
        String status,
        Integer attempt,
        String input,
        String output,
        String error,
        Long tokenIn,
        Long tokenOut,
        Integer latencyMs,
        OffsetDateTime startedAt,
        OffsetDateTime endedAt) {
}

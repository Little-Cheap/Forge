package com.forge.contracts.run;

import java.time.OffsetDateTime;

/** 运行摘要。mock=true 表示本次调用了 Mock 模型，运行记录会显式标注。 */
public record RunView(
        String id,
        String sessionId,
        String teamId,
        String teamName,
        String agentId,
        String agentName,
        String agentVersionId,
        String mode,
        String topology,
        String status,
        String goal,
        String output,
        Boolean mock,
        String errorCode,
        String errorMessage,
        Integer attempt,
        Long tokenIn,
        Long tokenOut,
        Long totalTokens,
        Integer turnCount,
        Integer stepCount,
        OffsetDateTime createdAt,
        OffsetDateTime startedAt,
        OffsetDateTime endedAt) {
}

package com.forge.contracts.run;

import java.time.OffsetDateTime;

/** Run 内的一次「推理 + 行动」循环。 */
public record RunTurnView(
        String id,
        Integer seq,
        String status,
        String agentId,
        String agentName,
        String input,
        String output,
        String error,
        OffsetDateTime startedAt,
        OffsetDateTime endedAt) {
}

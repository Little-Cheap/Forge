package com.forge.contracts.run;

import java.time.OffsetDateTime;

/** 检查点元信息：续跑从最新检查点恢复。 */
public record RunCheckpointView(
        Long seq,
        Long stateVersion,
        OffsetDateTime createdAt) {
}

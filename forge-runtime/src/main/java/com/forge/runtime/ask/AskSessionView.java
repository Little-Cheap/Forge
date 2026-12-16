package com.forge.runtime.ask;

import java.time.OffsetDateTime;

/** 问答会话视图。 */
public record AskSessionView(
        String id,
        String title,
        String channel,
        String status,
        String mode,
        String ticketId,
        long messageCount,
        OffsetDateTime lastActiveAt,
        OffsetDateTime createdAt) {
}

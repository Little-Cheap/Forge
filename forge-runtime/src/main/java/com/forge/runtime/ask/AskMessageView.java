package com.forge.runtime.ask;

import java.time.OffsetDateTime;
import java.util.List;

/** 会话消息视图，含引用、置信度与反馈。 */
public record AskMessageView(
        String id,
        String sessionId,
        String role,
        String content,
        List<Citation> citations,
        String confidence,
        String status,
        String model,
        boolean mock,
        String feedback,
        String feedbackReason,
        String feedbackComment,
        Integer latencyMs,
        OffsetDateTime createdAt) {
}

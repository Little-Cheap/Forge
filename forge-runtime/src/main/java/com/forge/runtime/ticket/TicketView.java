package com.forge.runtime.ticket;

import java.time.OffsetDateTime;
import java.util.List;

/** 工单列表/详情共用的字段。SLA 剩余时间在读取时按当前时间计算，不落库。 */
public record TicketView(
        String id,
        String ticketNo,
        String title,
        String description,
        String type,
        String priority,
        String status,
        String source,
        String requesterId,
        String requesterName,
        String contact,
        String assigneeId,
        String assigneeName,
        String groupName,
        String sessionId,
        List<String> tags,
        OffsetDateTime firstResponseDueAt,
        OffsetDateTime resolveDueAt,
        OffsetDateTime firstRespondedAt,
        OffsetDateTime resolvedAt,
        OffsetDateTime closedAt,
        int reopenCount,
        boolean knowledgeGap,
        Long firstResponseRemainingSeconds,
        Long resolveRemainingSeconds,
        boolean firstResponseBreached,
        boolean resolveBreached,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}

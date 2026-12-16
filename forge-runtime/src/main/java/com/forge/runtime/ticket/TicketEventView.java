package com.forge.runtime.ticket;

import java.time.OffsetDateTime;
import java.util.Map;

/** 工单系统事件：分派、状态变更、评论等，用于详情页时间线。 */
public record TicketEventView(
        String id,
        String ticketId,
        String type,
        String actorId,
        String actorName,
        String fromStatus,
        String toStatus,
        Map<String, Object> detail,
        OffsetDateTime createdAt) {
}

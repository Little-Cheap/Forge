package com.forge.contracts.channel;

import java.time.OffsetDateTime;

/**
 * 运行时向渠道网关推送的工单通知（内部接口）。
 *
 * <p>只包含卡片展示所需的摘要字段，不包含评论正文以外的会话内容；
 * 内部备注由运行时过滤，不会进入渠道。
 */
public record ChannelTicketNotification(
        String eventType,
        String eventKey,
        String ticketId,
        String ticketNo,
        String title,
        String status,
        String priority,
        String source,
        String requesterId,
        String requesterName,
        String assigneeId,
        String assigneeName,
        String groupName,
        String sessionId,
        String actorId,
        String actorName,
        String publicComment,
        OffsetDateTime occurredAt) {
}

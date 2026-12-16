package com.forge.runtime.ticket;

import java.time.OffsetDateTime;

/** 工单评论视图；internal 评论不会返回给普通提交人。 */
public record TicketCommentView(
        String id,
        String ticketId,
        String authorId,
        String authorName,
        String visibility,
        String body,
        OffsetDateTime createdAt) {
}

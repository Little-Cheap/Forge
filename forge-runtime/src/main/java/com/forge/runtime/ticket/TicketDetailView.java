package com.forge.runtime.ticket;

import java.util.List;
import java.util.Map;

/**
 * 工单详情。sessionContext 是创建工单时由服务端抓取的会话快照，
 * 普通提交人只看自己的工单，坐席/管理员可见全部；internal 评论对提交人隐藏。
 */
public record TicketDetailView(
        TicketView ticket,
        Map<String, Object> sessionContext,
        List<TicketCommentView> comments,
        List<TicketEventView> events) {
}

package com.forge.runtime.ticket;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 创建工单。带 sessionId 表示从问答会话转人工，服务端会自行读取会话上下文；
 * 不带队 sessionId 时仅坐席/管理员可手工建单。
 */
public record CreateTicketRequest(
        @Size(max = 200, message = "标题不能超过 200 字")
        String title,
        @Pattern(regexp = "consult|incident|complaint|request|other", message = "工单类型不合法")
        String type,
        @Pattern(regexp = "P0|P1|P2|P3", message = "优先级只能是 P0/P1/P2/P3")
        String priority,
        @Size(max = 5000, message = "补充说明不能超过 5000 字")
        String description,
        String sessionId,
        @Size(max = 200, message = "联系方式不能超过 200 字")
        String contact,
        @Size(max = 10, message = "标签最多 10 个")
        List<@Size(max = 32, message = "单个标签不能超过 32 字") String> tags) {
}

package com.forge.runtime.ticket;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 工单评论。public 对提交人可见，internal 仅坐席与管理员可见。 */
public record CreateTicketCommentRequest(
        @NotBlank(message = "评论内容不能为空")
        @Size(max = 5000, message = "评论不能超过 5000 字")
        String body,
        @Pattern(regexp = "public|internal", message = "评论可见范围不合法")
        String visibility) {
}

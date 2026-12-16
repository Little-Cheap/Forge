package com.forge.runtime.ask;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 发送问题。stream 仅作为客户端提示，最终以 Accept 头决定是否走 SSE。 */
public record SendMessageRequest(
        @NotBlank(message = "问题不能为空")
        @Size(max = 4000, message = "问题不能超过 4000 字")
        String content) {
}

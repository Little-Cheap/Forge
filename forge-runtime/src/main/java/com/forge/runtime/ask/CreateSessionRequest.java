package com.forge.runtime.ask;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 创建会话。title 可省略，首次提问后自动生成；channel 用于区分 Web 与飞书入口。 */
public record CreateSessionRequest(
        @Size(max = 120, message = "会话标题不能超过 120 字") String title,
        @Pattern(regexp = "web|feishu", message = "会话渠道只支持 web 或 feishu") String channel) {
}

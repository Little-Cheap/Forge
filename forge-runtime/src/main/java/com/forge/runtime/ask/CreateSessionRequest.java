package com.forge.runtime.ask;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 创建会话。title 可省略，首次提问后自动生成；channel 用于区分 Web、飞书与企业微信入口。 */
public record CreateSessionRequest(
        @Size(max = 120, message = "会话标题不能超过 120 字") String title,
        @Pattern(regexp = "web|feishu|wecom", message = "会话渠道只支持 web、feishu 或 wecom") String channel) {
}

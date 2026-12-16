package com.forge.channel.app;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 企业微信测试发送：接收人 userid 与群 chatid 二选一，格式支持 text/markdown/template_card。 */
public record WeComTestSendRequest(
        @Size(max = 128, message = "userid 不能超过 128 字") String toUser,
        @Size(max = 128, message = "chatid 不能超过 128 字") String chatId,
        @Pattern(regexp = "text|markdown|template_card", message = "格式只支持 text/markdown/template_card")
        String format,
        @Size(max = 2000, message = "测试文案不能超过 2000 字") String text) {
}

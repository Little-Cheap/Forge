package com.forge.channel.app;

import jakarta.validation.constraints.Size;

/** 测试发送：接收人二选一（open_id 或 chat_id），最多 200 字测试文案。 */
public record TestSendRequest(
        @Size(max = 128, message = "open_id 不能超过 128 字") String openId,
        @Size(max = 128, message = "chat_id 不能超过 128 字") String chatId,
        @Size(max = 200, message = "测试文案不能超过 200 字") String text) {
}

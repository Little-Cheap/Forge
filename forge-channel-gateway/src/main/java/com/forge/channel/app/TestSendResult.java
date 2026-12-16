package com.forge.channel.app;

import java.time.OffsetDateTime;

/** 测试发送结果；失败时给出稳定的错误码与可读原因，不返回飞书原始报文。 */
public record TestSendResult(
        boolean sent,
        String receiveIdType,
        String providerMessageId,
        long latencyMs,
        String code,
        String detail,
        OffsetDateTime sentAt) {
}

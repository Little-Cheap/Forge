package com.forge.channel.app;

import java.time.OffsetDateTime;
import java.util.List;

/** 渠道连接状态与自检结果。每个检查项都给出通过/失败/未知与可执行的修复提示。 */
public record ChannelStatusView(
        String status,
        boolean configured,
        boolean enabled,
        String callbackUrl,
        OffsetDateTime lastEventAt,
        OffsetDateTime lastVerifiedAt,
        String lastError,
        List<Check> checks) {

    public record Check(String key, String label, String status, String detail) {
    }
}

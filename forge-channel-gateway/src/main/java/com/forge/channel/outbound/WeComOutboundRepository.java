package com.forge.channel.outbound;

import java.util.Optional;
import java.util.UUID;

/**
 * 企业微信出站消息落库接口。JDBC 实现写 ch.outbound_message（沿用渠道基线表），
 * 测试用内存实现验证退避重试，不依赖数据库。
 */
public interface WeComOutboundRepository {

    /** 返回 false 表示 notify_key 冲突，消息已存在，不再重复发送。 */
    boolean insert(WeComOutboundMessage message);

    Optional<WeComOutboundMessage> load(UUID tenantId, UUID outboundId);

    void markSending(UUID tenantId, UUID outboundId);

    void markSent(UUID tenantId, UUID outboundId, String providerMessageId);

    /**
     * 记录一次失败。terminal=true 时状态置 dead（明确失败态），否则置 failed 并
     * 按 nextRetrySeconds 安排下次重试。
     */
    void markFailed(UUID tenantId, UUID outboundId, int retryCount, String error,
                    double nextRetrySeconds, boolean terminal);

    record WeComOutboundMessage(
            UUID id,
            UUID tenantId,
            UUID appId,
            String receiveIdType,
            String receiveId,
            String replyTo,
            String msgType,
            String content,
            String cardJson,
            String notifyKey,
            String status,
            int retryCount) {

        public boolean terminal() {
            return "sent".equals(status) || "dead".equals(status);
        }
    }
}

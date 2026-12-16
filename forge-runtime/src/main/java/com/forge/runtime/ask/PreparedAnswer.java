package com.forge.runtime.ask;

import com.forge.common.tenant.TenantContext;
import com.forge.runtime.gateway.ModelGatewayClient;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 一次问答在调用模型前的全部上下文，流式与非流式共用。 */
public record PreparedAnswer(
        TenantContext tenant,
        UUID sessionId,
        UUID userMessageId,
        String question,
        List<ModelGatewayClient.ChatMessage> modelMessages,
        List<Citation> citations,
        double topScore,
        boolean fallback,
        ModelGatewayClient.GatewayStatus gateway,
        int estimatedInputTokens,
        Instant startedAt) {

    public String confidence(double highThreshold, double mediumThreshold) {
        if (citations.isEmpty()) {
            return "low";
        }
        if (topScore >= highThreshold) {
            return "high";
        }
        return topScore >= mediumThreshold ? "medium" : "low";
    }
}

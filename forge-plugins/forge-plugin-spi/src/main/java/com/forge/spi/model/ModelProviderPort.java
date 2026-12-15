package com.forge.spi.model;

import java.util.List;
import java.util.Map;

/**
 * 模型供应商适配 SPI。运行时只引用平台别名，由网关负责路由；该接口只描述单次供应商调用。
 */
public interface ModelProviderPort {

    String provider();

    List<String> models();

    ModelResponse chat(ModelRequest request);

    record ModelRequest(
            String alias,
            String providerModel,
            List<ModelMessage> messages,
            List<Map<String, Object>> tools,
            Double temperature,
            Integer maxTokens,
            Map<String, Object> metadata) {
    }

    record ModelMessage(String role, String content) {
    }

    record ModelResponse(
            String provider,
            String model,
            String content,
            List<Map<String, Object>> toolCalls,
            String finishReason,
            ModelUsage usage) {
    }

    record ModelUsage(long inputTokens, long outputTokens, long cachedTokens) {
    }
}

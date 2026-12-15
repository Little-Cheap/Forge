package com.forge.modelgateway.provider;

import com.forge.common.error.ForgeException;
import com.forge.modelgateway.config.MockModelProperties;
import com.forge.spi.model.ModelProviderPort;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * M0 Mock Provider：固定回复、可配置延迟与错误率，用于离线开发与前端联调。
 * 真实供应商适配（DashScope/OpenAI/vLLM）在 M2 接入。
 */
@Component
public class MockModelProvider implements ModelProviderPort {

    private final MockModelProperties properties;

    public MockModelProvider(MockModelProperties properties) {
        this.properties = properties;
    }

    @Override
    public String provider() {
        return "mock";
    }

    @Override
    public List<String> models() {
        return properties.getAliases();
    }

    @Override
    public ModelResponse chat(ModelRequest request) {
        if (!properties.isEnabled()) {
            throw new ForgeException("MOCK_DISABLED", HttpStatus.SERVICE_UNAVAILABLE, "Mock 模型已关闭");
        }
        if (properties.getErrorRate() > 0
                && ThreadLocalRandom.current().nextDouble() < properties.getErrorRate()) {
            throw new ForgeException("PROVIDER_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE,
                    "模拟模型供应商不可用");
        }
        long inputTokens = estimateTokens(request.messages());
        long outputTokens = Math.max(1, properties.getReply().length() / 4);
        return new ModelResponse(provider(), request.alias(), properties.getReply(), List.of(), "stop",
                new ModelUsage(inputTokens, outputTokens, 0));
    }

    private long estimateTokens(List<ModelMessage> messages) {
        if (messages == null) {
            return 0;
        }
        long chars = messages.stream()
                .filter(message -> message.content() != null)
                .mapToLong(message -> message.content().length())
                .sum();
        return Math.max(1, chars / 4);
    }
}

package com.forge.modelgateway.provider;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.modelgateway.config.MockModelProperties;
import com.forge.modelgateway.config.ModelGatewayProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/**
 * 本地 Mock Provider：无密钥时的默认实现。
 *
 * <p>回复会优先摘录提示词中的检索片段，便于验证「检索 → 引用 → 答案」链路；
 * 所有内容都带有 Mock 标识，不伪装成真实模型结论。
 */
@Component
public class MockGatewayProvider implements GatewayProvider {

    private static final int CHUNK_SIZE = 12;

    private final MockModelProperties mockProperties;
    private final ModelGatewayProperties gatewayProperties;

    public MockGatewayProvider(MockModelProperties mockProperties, ModelGatewayProperties gatewayProperties) {
        this.mockProperties = mockProperties;
        this.gatewayProperties = gatewayProperties;
    }

    @Override
    public String id() {
        return "mock";
    }

    @Override
    public boolean mock() {
        return true;
    }

    @Override
    public Flux<String> streamChat(ChatCommand command) {
        if (!mockProperties.isEnabled()) {
            return Flux.error(new ForgeException("MOCK_DISABLED", HttpStatus.SERVICE_UNAVAILABLE,
                    "Mock 模型已关闭，请配置真实模型密钥"));
        }
        if (mockProperties.getErrorRate() > 0
                && ThreadLocalRandom.current().nextDouble() < mockProperties.getErrorRate()) {
            return Flux.error(new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR,
                    HttpStatus.SERVICE_UNAVAILABLE, "模拟模型供应商不可用"));
        }
        List<String> chunks = split(reply(command));
        if (mockProperties.getDelayMs() <= 0) {
            return Flux.fromIterable(chunks);
        }
        return Flux.fromIterable(chunks).delayElements(Duration.ofMillis(mockProperties.getDelayMs()));
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        return MockEmbeddings.embed(texts, gatewayProperties.embeddingDimension());
    }

    private String reply(ChatCommand command) {
        String excerpt = contextExcerpt(command.messages());
        if (excerpt != null) {
            return "（Mock Provider）根据检索到的知识片段，参考要点如下：\n\n"
                    + excerpt
                    + "\n\n以上为本地 Mock 回复，仅用于验证链路；配置模型密钥后可获得真实生成答案。";
        }
        return "（Mock Provider）" + mockProperties.getReply()
                + "\n当前未配置模型密钥，答案不基于真实推理，仅用于本地联调。";
    }

    private String contextExcerpt(List<Message> messages) {
        if (messages == null) {
            return null;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message message = messages.get(i);
            if (message == null || !"user".equals(message.role()) || message.content() == null) {
                continue;
            }
            int marker = message.content().indexOf("【知识片段】");
            if (marker < 0) {
                continue;
            }
            String context = message.content().substring(marker + "【知识片段】".length()).trim();
            int end = context.indexOf("\n\n");
            if (end > 0) {
                context = context.substring(0, end);
            }
            String compact = context.replaceAll("\\s+", " ").trim();
            if (compact.isEmpty()) {
                return null;
            }
            return compact.length() <= 220 ? compact : compact.substring(0, 220) + "…";
        }
        return null;
    }

    private List<String> split(String content) {
        List<String> chunks = new ArrayList<>();
        for (int i = 0; i < content.length(); i += CHUNK_SIZE) {
            chunks.add(content.substring(i, Math.min(content.length(), i + CHUNK_SIZE)));
        }
        return chunks.isEmpty() ? List.of("") : chunks;
    }
}

package com.forge.modelgateway.routing;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.modelgateway.config.ModelGatewayProperties;
import com.forge.modelgateway.provider.GatewayProvider;
import com.forge.modelgateway.provider.MockGatewayProvider;
import com.forge.modelgateway.provider.OpenAiCompatibleProvider;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/**
 * 按别名路由：未配置密钥统一走 Mock；配置后 chat 别名走 OpenAI 兼容模型，向量化走 embedding 模型。
 * 别名是运行时唯一可见的模型标识，供应商模型名只在网关内部使用。
 */
@Component
public class ModelRouter {

    private static final Logger log = LoggerFactory.getLogger(ModelRouter.class);

    private final ModelGatewayProperties properties;
    private final MockGatewayProvider mockProvider;
    private final OpenAiCompatibleProvider openAiProvider;

    public ModelRouter(ModelGatewayProperties properties, MockGatewayProvider mockProvider,
                       OpenAiCompatibleProvider openAiProvider) {
        this.properties = properties;
        this.mockProvider = mockProvider;
        this.openAiProvider = openAiProvider;
    }

    public boolean mockMode() {
        return !properties.provider().openai().configured();
    }

    public GatewayProvider activeProvider() {
        return mockMode() ? mockProvider : openAiProvider;
    }

    public List<String> chatAliases() {
        return properties.chatAliases();
    }

    public String embeddingAlias() {
        return properties.embeddingAlias();
    }

    public String chatModel(String alias) {
        requireChatAlias(alias);
        return mockMode() ? alias : properties.provider().openai().chatModel();
    }

    public String embeddingModel() {
        return mockMode() ? properties.embeddingAlias() : properties.provider().openai().embeddingModel();
    }

    public Flux<GatewayProvider.ChatChunk> streamChat(String alias, List<GatewayProvider.Message> messages,
                                                      Double temperature, Integer maxTokens,
                                                      List<GatewayProvider.ToolSpec> tools,
                                                      String toolChoice) {
        GatewayProvider.ChatCommand command = command(alias, messages, temperature, maxTokens,
                tools, toolChoice);
        GatewayProvider provider = activeProvider();
        Flux<GatewayProvider.ChatChunk> stream = provider.streamChat(command);
        if (mockMode() || !properties.fallbackToMock()) {
            return stream;
        }
        return stream.onErrorResume(error -> {
            log.warn("模型供应商失败，按配置降级到 Mock：{}", error.getMessage());
            return mockProvider.streamChat(command);
        });
    }

    public GatewayProvider.ChatResult complete(String alias, List<GatewayProvider.Message> messages,
                                               Double temperature, Integer maxTokens,
                                               List<GatewayProvider.ToolSpec> tools,
                                               String toolChoice) {
        GatewayProvider.ChatCommand command = command(alias, messages, temperature, maxTokens,
                tools, toolChoice);
        try {
            return activeProvider().complete(command);
        } catch (RuntimeException ex) {
            if (mockMode() || !properties.fallbackToMock()) {
                throw ex;
            }
            log.warn("模型供应商失败，按配置降级到 Mock：{}", ex.getMessage());
            return mockProvider.complete(command);
        }
    }

    public List<float[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        return activeProvider().embed(texts);
    }

    public String note() {
        if (mockMode()) {
            return "未配置模型密钥，使用本地 Mock Provider（仅验证链路，答案不代表真实模型能力）";
        }
        return "使用 OpenAI 兼容 Provider：" + properties.provider().openai().baseUrl();
    }

    private GatewayProvider.ChatCommand command(String alias, List<GatewayProvider.Message> messages,
                                                Double temperature, Integer maxTokens,
                                                List<GatewayProvider.ToolSpec> tools,
                                                String toolChoice) {
        String model = chatModel(alias);
        return new GatewayProvider.ChatCommand(alias, model, messages, temperature, maxTokens,
                tools == null ? List.of() : tools, toolChoice);
    }

    private void requireChatAlias(String alias) {
        if (alias == null || !properties.chatAliases().contains(alias)) {
            throw ForgeException.badRequest(ErrorCodes.MODEL_ALIAS_NOT_FOUND,
                    "未知模型别名：" + alias + "，可用别名：" + String.join("、", properties.chatAliases()));
        }
    }
}

package com.forge.modelgateway.provider;

import java.util.List;
import reactor.core.publisher.Flux;

/**
 * 网关内部供应商抽象：只描述「一次对话/一次向量化」，
 * 与对外 OpenAI 兼容协议解耦，便于后续接入 DashScope / vLLM。
 */
public interface GatewayProvider {

    String id();

    boolean mock();

    Flux<String> streamChat(ChatCommand command);

    List<float[]> embed(List<String> texts);

    record Message(String role, String content) {
    }

    record ChatCommand(
            String alias,
            String model,
            List<Message> messages,
            Double temperature,
            Integer maxTokens) {
    }
}

package com.forge.contracts.agent;

import java.util.List;

/** Agent 创建模板：系统提示、默认模型别名、工具与知识库引用。 */
public record AgentTemplateView(
        String key,
        String name,
        String description,
        String defaultKeyPrefix,
        String modelAlias,
        String systemPrompt,
        List<String> tools,
        List<String> kbRefs,
        String suggestedRole) {
}

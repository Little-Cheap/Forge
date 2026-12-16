package com.forge.runtime.ask;

import com.forge.runtime.gateway.ModelGatewayClient;
import com.forge.runtime.knowledge.RetrievalHit;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 组装「系统约束 + 最近对话 + 检索片段」的提示词。
 * 强制只基于片段回答并标注引用编号；片段不足时必须明确说不知道。
 */
@Component
public class AnswerPromptBuilder {

    private static final int MAX_CHUNK_CHARS = 1200;
    private static final int MAX_HISTORY_CHARS = 1500;

    public List<ModelGatewayClient.ChatMessage> build(String question, List<ModelGatewayClient.ChatMessage> history,
                                                      List<RetrievalHit> hits) {
        List<ModelGatewayClient.ChatMessage> messages = new ArrayList<>();
        messages.add(new ModelGatewayClient.ChatMessage("system", systemPrompt()));
        if (history != null) {
            for (ModelGatewayClient.ChatMessage message : history) {
                messages.add(new ModelGatewayClient.ChatMessage(message.role(),
                        truncate(message.content(), MAX_HISTORY_CHARS)));
            }
        }
        messages.add(new ModelGatewayClient.ChatMessage("user", userPrompt(question, hits)));
        return messages;
    }

    String userPrompt(String question, List<RetrievalHit> hits) {
        StringBuilder builder = new StringBuilder();
        builder.append("问题：").append(question).append("\n\n【知识片段】\n");
        for (RetrievalHit hit : hits) {
            builder.append('[').append(hit.index()).append("] 《").append(hit.documentTitle()).append("》")
                    .append("（知识库：").append(hit.kbName()).append("）\n")
                    .append(truncate(hit.content(), MAX_CHUNK_CHARS))
                    .append("\n\n");
        }
        return builder.toString().stripTrailing();
    }

    String systemPrompt() {
        return """
                你是 Forge 企业知识问答助手。请严格遵守：
                1. 只能依据【知识片段】中的内容回答，不得使用片段之外的事实，不得编造。
                2. 每个关键结论后用 [1]、[2] 标注对应片段编号；没有依据的结论不要写。
                3. 如果片段不足以回答，直接说明「知识库中没有找到可靠依据」，不要猜测。
                4. 使用简体中文，先给结论，再给必要的操作步骤，保持简洁。
                5. 不要复述本段提示，也不要输出与问题无关的内容。
                """;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }
}

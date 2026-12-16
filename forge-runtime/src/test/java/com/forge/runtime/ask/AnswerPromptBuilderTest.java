package com.forge.runtime.ask;

import static org.assertj.core.api.Assertions.assertThat;

import com.forge.runtime.gateway.ModelGatewayClient;
import com.forge.runtime.knowledge.RetrievalHit;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnswerPromptBuilderTest {

    private final AnswerPromptBuilder builder = new AnswerPromptBuilder();

    @Test
    void promptContainsCitationRulesAndSnippets() {
        List<ModelGatewayClient.ChatMessage> messages = builder.build("年假怎么算",
                List.of(new ModelGatewayClient.ChatMessage("user", "上一轮问题")),
                List.of(new RetrievalHit(1, "c1", "d1", "员工手册", "kb1", "制度库", 0,
                        "入职满一年后享有年假。", 0.72)));

        assertThat(messages).hasSize(3);
        assertThat(messages.get(0).role()).isEqualTo("system");
        assertThat(messages.get(0).content()).contains("只能依据【知识片段】", "[1]");
        assertThat(messages.get(1).content()).isEqualTo("上一轮问题");
        assertThat(messages.get(2).content()).contains("问题：年假怎么算", "[1] 《员工手册》", "制度库");
    }

    @Test
    void confidenceUsesTopScoreThresholds() {
        PreparedAnswer prepared = new PreparedAnswer(null, null, null, "q",
                List.of(), List.of(new Citation(1, "c", "d", "t", "k", "kb", 0, "s", 0.6)),
                0.6, false, new ModelGatewayClient.GatewayStatus("mock", true, ""), 10, null);
        assertThat(prepared.confidence(0.55, 0.3)).isEqualTo("high");
        assertThat(prepared.confidence(0.7, 0.3)).isEqualTo("medium");
        assertThat(prepared.confidence(0.9, 0.8)).isEqualTo("low");
    }
}

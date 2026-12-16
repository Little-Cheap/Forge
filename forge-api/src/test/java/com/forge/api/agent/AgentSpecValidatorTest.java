package com.forge.api.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.forge.common.error.ForgeException;
import com.forge.contracts.agent.AgentToolRef;
import com.forge.contracts.agent.CreateAgentRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AgentSpecValidatorTest {

    private final AgentTemplates templates = new AgentTemplates();

    @Test
    void builds_template_spec_with_model_tools_and_knowledge() {
        CreateAgentRequest request = new CreateAgentRequest("research-1", "分析员 1", "验证",
                "research_analyst", null, null, null, null, null,
                List.of("kb-product"), null, List.of("agent_developer"), 5, 15, 240, 50000, null);

        Map<String, Object> document = AgentSpecValidator.build(request,
                templates.require("research_analyst"));
        Map<String, Object> spec = AgentSpec.asMap(document.get("spec"));

        assertThat(AgentSpec.modelAlias(spec)).isEqualTo("forge-standard");
        assertThat(AgentSpec.asStringList(AgentSpec.asMap(spec.get("knowledge")).get("kbRefs")))
                .containsExactly("kb-product");
        assertThat(AgentSpec.asListOfMaps(spec.get("tools"))).hasSize(2);
        assertThat(AgentSpec.asMap(spec.get("limits")).get("maxTurns")).isEqualTo(5);
        assertThat(AgentSpec.asMap(spec.get("permissions")).get("roles"))
                .asList().containsExactly("agent_developer");
    }

    @Test
    void manual_agent_requires_system_prompt() {
        CreateAgentRequest request = new CreateAgentRequest("manual-agent", "手工", null,
                null, "forge-standard", 0.2, 512, null, List.of(), List.of(),
                "tenant", List.of(), 3, 8, 120, 20000, null);

        assertThatThrownBy(() -> AgentSpecValidator.build(request, null))
                .isInstanceOf(ForgeException.class)
                .hasMessageContaining("系统提示");
    }

    @Test
    void rejects_invalid_tool_reference() {
        CreateAgentRequest request = new CreateAgentRequest("bad-tool", "坏工具", null,
                null, "forge-standard", 0.2, 512, "系统提示",
                List.of(new AgentToolRef("http://evil", "allow")), List.of(),
                "tenant", List.of(), 3, 8, 120, 20000, null);

        assertThatThrownBy(() -> AgentSpecValidator.build(request, null))
                .isInstanceOf(ForgeException.class)
                .hasFieldOrPropertyWithValue("code", "AGENT_SPEC_INVALID");
    }

    @Test
    void templates_are_unique_and_have_prompts() {
        assertThat(templates.list()).hasSizeGreaterThanOrEqualTo(4);
        assertThat(templates.list()).allSatisfy(template ->
                assertThat(template.systemPrompt()).isNotBlank());
        assertThat(templates.list()).extracting("key").doesNotHaveDuplicates();
    }
}

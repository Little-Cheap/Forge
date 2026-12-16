package com.forge.contracts.agent;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 手动创建 Agent。选择 templateKey 时先用模板默认值，再叠加本请求中的显式字段；
 * 未选择模板时必须提供 systemPrompt 与 modelAlias。
 */
public record CreateAgentRequest(
        @NotBlank(message = "Agent key 不能为空")
        @Pattern(regexp = "^[a-z][a-z0-9-]{2,31}$", message = "Agent key 需匹配 ^[a-z][a-z0-9-]{2,31}$")
        String key,

        @NotBlank(message = "Agent 名称不能为空")
        @Size(max = 80, message = "Agent 名称不能超过 80 个字符")
        String name,

        @Size(max = 500, message = "Agent 描述不能超过 500 个字符")
        String description,

        String templateKey,

        @Pattern(regexp = "^[a-z][a-z0-9-]{1,63}$", message = "模型别名需匹配 ^[a-z][a-z0-9-]{1,63}$")
        String modelAlias,

        Double temperature,

        @Min(value = 64, message = "maxOutputTokens 不能小于 64")
        @Max(value = 8192, message = "maxOutputTokens 不能大于 8192")
        Integer maxOutputTokens,

        @Size(max = 8000, message = "系统提示不能超过 8000 个字符")
        String systemPrompt,

        @Valid
        List<AgentToolRef> tools,

        List<String> kbRefs,

        @Pattern(regexp = "^(private|team|tenant)$", message = "可见范围只能是 private/team/tenant")
        String visibility,

        List<String> roles,

        @Min(value = 1, message = "maxTurns 不能小于 1")
        @Max(value = 20, message = "maxTurns 不能大于 20")
        Integer maxTurns,

        @Min(value = 1, message = "maxSteps 不能小于 1")
        @Max(value = 40, message = "maxSteps 不能大于 40")
        Integer maxSteps,

        @Min(value = 10, message = "timeoutSeconds 不能小于 10")
        @Max(value = 3600, message = "timeoutSeconds 不能大于 3600")
        Integer timeoutSeconds,

        @Min(value = 1000, message = "maxTokensPerRun 不能小于 1000")
        @Max(value = 1000000, message = "maxTokensPerRun 不能大于 1000000")
        Integer maxTokensPerRun,

        @Size(max = 200, message = "变更说明不能超过 200 个字符")
        String changelog) {
}

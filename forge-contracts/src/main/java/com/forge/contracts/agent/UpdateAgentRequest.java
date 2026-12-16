package com.forge.contracts.agent;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 更新 Agent 元信息或归档状态；配置变更必须创建新版本。 */
public record UpdateAgentRequest(
        @Size(max = 80, message = "Agent 名称不能超过 80 个字符")
        String name,

        @Size(max = 500, message = "Agent 描述不能超过 500 个字符")
        String description,

        @Pattern(regexp = "^(active|archived)$", message = "状态只能是 active/archived")
        String status,

        @Pattern(regexp = "^(private|team|tenant)$", message = "可见范围只能是 private/team/tenant")
        String visibility) {
}

package com.forge.contracts.agent;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** Agent 工具引用：内置工具或 MCP 工具，策略决定运行时是否需要审批。 */
public record AgentToolRef(
        @NotBlank(message = "工具引用不能为空")
        @Pattern(regexp = "^(builtin|mcp):[a-z][a-z0-9_.-]{1,63}$",
                message = "工具引用需匹配 builtin:xxx 或 mcp:xxx")
        String ref,

        @Pattern(regexp = "^(allow|approval|deny)$", message = "工具策略只能是 allow/approval/deny")
        String policy) {
}

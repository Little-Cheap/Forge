package com.forge.contracts.run;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/** 创建一次运行：agentId 与 teamId 二选一。 */
public record CreateRunRequest(
        String teamId,

        String agentId,

        @NotBlank(message = "运行目标不能为空")
        @Size(max = 2000, message = "运行目标不能超过 2000 字")
        String goal,

        Map<String, Object> inputs,

        /**
         * 模型发起（或调试显式提供）的工具调用序列。运行时按顺序真实执行，
         * 并经过策略、审批、凭据租约、出网白名单与审计。
         */
        List<ToolCallRequest> toolCalls) {

    public record ToolCallRequest(
            @NotBlank(message = "工具引用不能为空")
            @Size(max = 128, message = "工具引用不能超过 128 字")
            String toolRef,

            Map<String, Object> arguments) {
    }
}

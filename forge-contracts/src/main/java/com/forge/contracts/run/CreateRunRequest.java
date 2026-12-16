package com.forge.contracts.run;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;

/** 创建一次运行：agentId 与 teamId 二选一。 */
public record CreateRunRequest(
        String teamId,

        String agentId,

        @NotBlank(message = "运行目标不能为空")
        @Size(max = 2000, message = "运行目标不能超过 2000 字")
        String goal,

        Map<String, Object> inputs) {
}

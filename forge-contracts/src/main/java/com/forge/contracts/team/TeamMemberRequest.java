package com.forge.contracts.team;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 团队成员：agentId 必须指向同租户已发布 Agent。 */
public record TeamMemberRequest(
        @NotBlank(message = "成员 Agent 不能为空")
        String agentId,

        @NotBlank(message = "成员角色不能为空")
        @Size(max = 120, message = "成员角色不能超过 120 个字符")
        String role,

        @Pattern(regexp = "^(sync|background)$", message = "委派方式只能是 sync/background")
        String delegation,

        @Min(value = 1, message = "maxConcurrency 不能小于 1")
        @Max(value = 4, message = "maxConcurrency 不能大于 4")
        Integer maxConcurrency) {
}

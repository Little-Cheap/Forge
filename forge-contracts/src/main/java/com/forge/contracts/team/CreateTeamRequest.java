package com.forge.contracts.team;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 创建团队：P4 只支持 supervisor（协调者拆解+成员执行+汇总）与 pipeline（固定阶段串行）。
 * members 的顺序即 pipeline 阶段顺序。
 */
public record CreateTeamRequest(
        @NotBlank(message = "团队 key 不能为空")
        @Pattern(regexp = "^[a-z][a-z0-9-]{2,31}$", message = "团队 key 需匹配 ^[a-z][a-z0-9-]{2,31}$")
        String key,

        @NotBlank(message = "团队名称不能为空")
        @Size(max = 80, message = "团队名称不能超过 80 个字符")
        String name,

        @Size(max = 500, message = "团队描述不能超过 500 个字符")
        String description,

        @NotBlank(message = "必须选择协作拓扑")
        @Pattern(regexp = "^(supervisor|pipeline)$", message = "拓扑只能是 supervisor/pipeline")
        String topology,

        String coordinatorAgentId,

        @Valid
        List<TeamMemberRequest> members,

        @Min(value = 30, message = "maxWallClockSeconds 不能小于 30")
        @Max(value = 3600, message = "maxWallClockSeconds 不能大于 3600")
        Integer maxWallClockSeconds,

        @Min(value = 1000, message = "maxTokensPerRun 不能小于 1000")
        @Max(value = 1000000, message = "maxTokensPerRun 不能大于 1000000")
        Integer maxTokensPerRun,

        @Pattern(regexp = "^(coordinator-summary|last-stage|concat)$",
                message = "汇总策略只能是 coordinator-summary/last-stage/concat")
        String synthesisStrategy) {
}

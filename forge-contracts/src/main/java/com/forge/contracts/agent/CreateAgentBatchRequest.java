package com.forge.contracts.agent;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 模板驱动的批量生成：只按固定模板复制，不做无约束自主生成。 */
public record CreateAgentBatchRequest(
        @NotBlank(message = "必须选择模板")
        String templateKey,

        @Min(value = 1, message = "单批至少创建 1 个 Agent")
        @Max(value = 10, message = "单批最多创建 10 个 Agent")
        Integer count,

        @NotBlank(message = "key 前缀不能为空")
        @Pattern(regexp = "^[a-z][a-z0-9-]{1,20}$", message = "key 前缀需匹配 ^[a-z][a-z0-9-]{1,20}$")
        String keyPrefix,

        @NotBlank(message = "名称前缀不能为空")
        @Size(max = 40, message = "名称前缀不能超过 40 个字符")
        String namePrefix,

        @Size(max = 500, message = "描述不能超过 500 个字符")
        String description,

        @Pattern(regexp = "^[a-z][a-z0-9-]{1,63}$", message = "模型别名需匹配 ^[a-z][a-z0-9-]{1,63}$")
        String modelAlias) {
}

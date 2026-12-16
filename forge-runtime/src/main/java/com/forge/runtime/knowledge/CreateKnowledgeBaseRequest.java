package com.forge.runtime.knowledge;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 创建知识库。key 省略时按名称生成租户内唯一键。 */
public record CreateKnowledgeBaseRequest(
        @NotBlank(message = "知识库名称不能为空")
        @Size(max = 120, message = "知识库名称不能超过 120 字")
        String name,

        @Size(max = 500, message = "用途说明不能超过 500 字")
        String description,

        @Pattern(regexp = "tenant|admins", message = "visibility 只能是 tenant 或 admins")
        String visibility,

        @Pattern(regexp = "[a-z0-9][a-z0-9-]{1,39}", message = "key 只能是小写字母、数字与短横线，长度 2-40")
        String key) {
}

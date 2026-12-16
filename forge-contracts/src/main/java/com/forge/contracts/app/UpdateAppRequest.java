package com.forge.contracts.app;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 更新应用基本信息；key 与 owner 不可改。 */
public record UpdateAppRequest(
        @Size(max = 80, message = "应用名称不能超过 80 个字符")
        String name,

        @Size(max = 500, message = "应用描述不能超过 500 个字符")
        String description,

        @Pattern(regexp = "^(active|archived)$", message = "状态只能是 active/archived")
        String status) {
}

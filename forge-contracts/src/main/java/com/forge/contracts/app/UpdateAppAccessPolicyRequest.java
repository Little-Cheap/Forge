package com.forge.contracts.app;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;

/** 更新应用访问策略：可见范围、可访问角色与是否允许匿名。 */
public record UpdateAppAccessPolicyRequest(
        @NotBlank(message = "可见范围不能为空")
        @Pattern(regexp = "^(private|roles|tenant)$", message = "可见范围只能是 private/roles/tenant")
        String visibility,

        @NotNull(message = "roles 不能为 null，可为空数组")
        List<String> roles,

        @NotNull(message = "allowAnonymous 不能为 null")
        Boolean allowAnonymous) {
}

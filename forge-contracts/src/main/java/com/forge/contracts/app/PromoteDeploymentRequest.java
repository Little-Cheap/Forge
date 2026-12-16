package com.forge.contracts.app;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 将同一版本推进到目标环境（dev → staging → prod）。 */
public record PromoteDeploymentRequest(
        @NotBlank(message = "目标环境不能为空")
        @Pattern(regexp = "^(dev|staging|prod)$", message = "目标环境只能是 dev/staging/prod")
        String environment) {
}

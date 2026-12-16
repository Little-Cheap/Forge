package com.forge.contracts.app;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 部署已发布版本；version 为空时取最新 published 版本。 */
public record DeployAppRequest(
        @NotBlank(message = "部署环境不能为空")
        @Pattern(regexp = "^(dev|staging|prod)$", message = "部署环境只能是 dev/staging/prod")
        String environment,

        Integer version) {
}

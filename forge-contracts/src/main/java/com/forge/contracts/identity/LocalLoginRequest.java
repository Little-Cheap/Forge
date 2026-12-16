package com.forge.contracts.identity;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

/** POST /api/v1/auth/local/login：仅 local 环境可用的账号密码登录。 */
public record LocalLoginRequest(
        @NotBlank String tenantCode,
        @NotBlank @Email String email,
        @NotBlank String password) {
}

package com.forge.contracts.identity;

/** GET /api/v1/auth/config：登录页需要的公开认证配置，不包含任何密钥。 */
public record AuthConfigView(
        String env,
        String mode,
        boolean localLoginEnabled,
        boolean oidcEnabled,
        String oidcDisplayName,
        String defaultTenantCode) {
}

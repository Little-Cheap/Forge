package com.forge.common.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 服务级基础配置。所有配置项带默认值并在启动时校验，失败优于运行时报错。
 *
 * <p>密钥只允许来自环境变量/K8s Secret，禁止写进仓库。
 */
@ConfigurationProperties(prefix = "forge")
@Validated
public record ForgeProperties(
        @DefaultValue("local")
        @Pattern(regexp = "local|dev|staging|prod", message = "forge.env 只能是 local/dev/staging/prod")
        String env,

        @DefaultValue("forge-service")
        @NotBlank
        String service,

        @DefaultValue
        @NotNull
        @Valid
        Auth auth,

        @DefaultValue
        @NotNull
        @Valid
        Tenancy tenancy,

        @DefaultValue
        @NotNull
        @Valid
        Internal internal,

        @DefaultValue
        @NotNull
        @Valid
        Audit audit,

        @DefaultValue
        @NotNull
        @Valid
        Gateway gateway,

        @DefaultValue
        @NotNull
        @Valid
        Mcp mcp) {

    /**
     * dev 模式用请求头模拟身份，只允许本地环境；生产误配时启动直接失败。
     */
    @AssertTrue(message = "forge.auth.mode=dev 只允许在 forge.env=local 时使用")
    public boolean isDevAuthAllowed() {
        return auth == null || auth.mode() != Auth.Mode.dev || "local".equals(env);
    }

    public record Auth(@DefaultValue("dev") @NotNull Mode mode) {
        public enum Mode {
            dev,
            jwt
        }
    }

    public record Tenancy(
            @DefaultValue("018f0000-0000-7000-8000-000000000001") @NotNull UUID defaultTenantId,
            @DefaultValue("018f0000-0000-7000-8000-000000000101") @NotNull UUID defaultUserId,
            @DefaultValue("demo") @NotBlank String defaultTenantCode,
            @DefaultValue("tenant_admin") @NotNull List<String> defaultRoles) {
    }

    public record Internal(@DefaultValue("local-internal-token") @NotBlank String token) {
    }

    public record Audit(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("200") int batchSize) {
    }

    public record Gateway(
            @DefaultValue("http://localhost:8083") @NotBlank String baseUrl,
            @DefaultValue("3000") int timeoutMs) {
    }

    /**
     * MCP 工具治理配置。master-key 只允许来自环境变量或 K8s Secret；
     * local 环境为空时使用测试密钥，非 local 环境保存凭据会直接失败。
     */
    public record Mcp(
            @DefaultValue("") String masterKey,
            @DefaultValue("5") int connectTimeoutSeconds,
            @DefaultValue("30") int requestTimeoutSeconds,
            @DefaultValue("60") int credentialLeaseSeconds,
            @DefaultValue("true") boolean allowLocalEndpoints) {
    }
}

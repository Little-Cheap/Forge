package com.forge.common.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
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
     * dev 模式仅供模型网关等内部服务本地联调时使用，只允许本地环境；生产误配时启动直接失败。
     */
    @AssertTrue(message = "forge.auth.mode=dev 只允许在 forge.env=local 时使用")
    public boolean isDevAuthAllowed() {
        return auth == null || auth.mode() != Auth.Mode.dev || "local".equals(env);
    }

    /** 账号密码登录只允许本地环境，生产必须关闭，避免绕过企业 IdP。 */
    @AssertTrue(message = "forge.auth.local-login-enabled 只允许在 forge.env=local 时开启")
    public boolean isLocalLoginAllowed() {
        return auth == null || !auth.localLoginEnabled() || "local".equals(env);
    }

    /** 非本地环境必须使用 OIDC，禁止退回本地密码或开发头身份。 */
    @AssertTrue(message = "forge.env 非 local 时 forge.auth.mode 必须为 oidc")
    public boolean isNonLocalModeValid() {
        return auth == null || "local".equals(env) || auth.mode() == Auth.Mode.oidc;
    }

    /** 非本地环境必须显式提供会话签名密钥，禁止使用仓库内默认值。 */
    @AssertTrue(message = "forge.env 非 local 时必须配置 forge.auth.session-signing-key")
    public boolean isSessionSigningKeyConfigured() {
        return auth == null || "local".equals(env)
                || (auth.sessionSigningKey() != null && !auth.sessionSigningKey().isBlank());
    }

    /** 开启 OIDC 时必须提供 issuer 与 client-id。 */
    @AssertTrue(message = "开启 OIDC 时必须配置 forge.auth.oidc.issuer 与 client-id")
    public boolean isOidcConfigured() {
        if (auth == null || auth.oidc() == null || !auth.oidc().enabled()) {
            return true;
        }
        return notBlank(auth.oidc().issuer()) && notBlank(auth.oidc().clientId());
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 认证配置。
     *
     * <p>会话使用 HttpOnly Cookie 承载自签 JWT（HS256），issuer/audience/过期时间由各服务本地校验；
     * OIDC 仅用于换取身份，兑换成功后统一收敛为平台会话。
     */
    public record Auth(
            @DefaultValue("dev") @NotNull Mode mode,
            @DefaultValue("false") boolean localLoginEnabled,
            @DefaultValue("forge") @NotBlank String sessionIssuer,
            @DefaultValue("forge-platform") @NotBlank String sessionAudience,
            @DefaultValue("") String sessionSigningKey,
            @DefaultValue("480") int sessionTtlMinutes,
            @DefaultValue("false") boolean cookieSecure,
            @DefaultValue @NotNull @Valid Oidc oidc) {

        /** 存在辅助构造器时显式指定绑定用主构造器，避免配置绑定无法推断。 */
        @ConstructorBinding
        public Auth {
        }

        /** 兼容旧测试与仅关心 mode 的构造调用。 */
        public Auth(Mode mode) {
            this(mode, true, "forge", "forge-platform", "", 480, false, Oidc.disabled());
        }

        public enum Mode {
            dev,
            local,
            oidc
        }
    }

    /** OIDC 授权码 + PKCE 配置；issuer 可指向 Keycloak / 企业 IdP。 */
    public record Oidc(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("") String issuer,
            @DefaultValue("") String clientId,
            @DefaultValue("") String clientSecret,
            @DefaultValue("http://localhost:8081/api/v1/auth/oidc/callback") String redirectUri,
            @DefaultValue("openid profile email") String scopes,
            @DefaultValue("false") boolean jitProvision,
            @DefaultValue("http://localhost:5173") String consoleBaseUrl) {

        public static Oidc disabled() {
            return new Oidc(false, "", "", "", "http://localhost:8081/api/v1/auth/oidc/callback",
                    "openid profile email", false, "http://localhost:5173");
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

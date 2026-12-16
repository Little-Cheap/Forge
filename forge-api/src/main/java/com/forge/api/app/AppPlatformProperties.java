package com.forge.api.app;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 应用平台配置。local 驱动在本地写静态产物并托管真实进程；k8s 驱动只生成清单。
 * 生产环境应把 local.enabled 置为 false，并由 Ingress/网关执行访问控制。
 */
@ConfigurationProperties(prefix = "forge.app")
@Validated
public record AppPlatformProperties(
        @DefaultValue("true") boolean enabled,

        @DefaultValue("http://localhost:8081") @NotBlank String publicBaseUrl,

        @DefaultValue("http://localhost:5173") @NotBlank String consoleBaseUrl,

        @DefaultValue @NotNull @Valid Local local,

        @DefaultValue @NotNull @Valid K8s k8s) {

    public record Local(
            @DefaultValue(".run/apps") @NotBlank String runDir,
            @DefaultValue("18100") @Min(1024) @Max(65000) int portMin,
            @DefaultValue("18199") @Min(1024) @Max(65000) int portMax,
            @DefaultValue("127.0.0.1") @NotBlank String bindHost,
            @DefaultValue("python3") @NotBlank String python,
            @DefaultValue("10000") @Min(500) int startTimeoutMs,
            @DefaultValue("3000") @Min(200) int healthTimeoutMs) {
    }

    public record K8s(
            @DefaultValue("apps.forge.example.com") @NotBlank String domain,
            @DefaultValue("nginx") @NotBlank String ingressClass,
            @DefaultValue("ghcr.io/forge/app-runtime:0.1.0") @NotBlank String image,
            @DefaultValue("forge-apps") @NotBlank String namespacePrefix,
            @DefaultValue("8080") @Min(1) @Max(65535) int containerPort) {
    }
}

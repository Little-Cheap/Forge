package com.forge.runtime.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** 运行时通过 forge-api 的内部接口写审计，不直接访问 audit schema。 */
@ConfigurationProperties(prefix = "forge.audit-client")
@Validated
public record AuditClientProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("http://localhost:8081") @NotBlank String baseUrl,
        @DefaultValue("3000") long timeoutMs) {
}

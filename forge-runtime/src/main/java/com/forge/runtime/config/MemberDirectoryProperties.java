package com.forge.runtime.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** 运行时通过 forge-api 的内部成员接口解析工单提交人/处理人显示名。 */
@ConfigurationProperties(prefix = "forge.member-directory")
@Validated
public record MemberDirectoryProperties(
        @DefaultValue("http://localhost:8081") @NotBlank String baseUrl,
        @DefaultValue("2000") long timeoutMs) {
}

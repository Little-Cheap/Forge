package com.forge.modelgateway.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 模型网关路由配置。
 *
 * <p>未配置 {@code forge.model.provider.openai.api-key} 时全部别名走本地 Mock Provider，
 * 保证离线可跑；配置后在界面与响应头中标识真实供应商。密钥只允许来自环境变量。
 */
@ConfigurationProperties(prefix = "forge.model")
@Validated
public record ModelGatewayProperties(
        @DefaultValue
        @NotNull
        @Valid
        Provider provider,

        @DefaultValue("1024")
        @Min(64)
        @Max(4096)
        int embeddingDimension,

        /** 供应商失败时是否降级到 Mock；默认关闭，避免生产静默伪造答案。 */
        @DefaultValue("false")
        boolean fallbackToMock,

        @DefaultValue({"forge-standard", "forge-economy", "forge-reasoning"})
        List<String> chatAliases,

        @DefaultValue("forge-embedding")
        @NotBlank
        String embeddingAlias) {

    public record Provider(@DefaultValue @NotNull @Valid Openai openai) {
    }

    public record Openai(
            @DefaultValue("") String apiKey,
            @DefaultValue("https://api.openai.com/v1") @NotBlank String baseUrl,
            @DefaultValue("gpt-4.1-mini") @NotBlank String chatModel,
            @DefaultValue("text-embedding-3-small") @NotBlank String embeddingModel,
            @DefaultValue("60") @Min(1) @Max(300) int timeoutSeconds) {

        public boolean configured() {
            return apiKey != null && !apiKey.isBlank();
        }
    }
}

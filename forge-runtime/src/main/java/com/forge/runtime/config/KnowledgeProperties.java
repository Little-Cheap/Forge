package com.forge.runtime.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** 知识摄取与检索参数。P1 只支持 txt/md，原文暂存数据库。 */
@ConfigurationProperties(prefix = "forge.knowledge")
@Validated
public record KnowledgeProperties(
        @DefaultValue("5242880") @Min(1024) @Max(52428800) long maxUploadBytes,
        @DefaultValue("600") @Min(100) @Max(4000) int chunkSize,
        @DefaultValue("80") @Min(0) @Max(1000) int chunkOverlap,
        @DefaultValue("5") @Min(1) @Max(20) int defaultTopK,
        @DefaultValue("20") @Min(1) @Max(50) int maxTopK,
        @DefaultValue("0.12") @DecimalMin("0.0") @DecimalMax("1.0") double minScore,
        @DefaultValue("16") @Min(1) @Max(64) int embeddingBatchSize,
        @DefaultValue("1024") @Min(64) @Max(4096) int embeddingDimension,
        @DefaultValue("50") @Min(1) @Max(200) int chunkPreviewLimit) {
}

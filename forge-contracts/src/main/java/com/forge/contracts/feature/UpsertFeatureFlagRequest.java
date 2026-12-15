package com.forge.contracts.feature;

import jakarta.validation.constraints.NotNull;
import java.util.Map;

/** 创建或更新功能开关（PUT 语义，幂等）。 */
public record UpsertFeatureFlagRequest(
        @NotNull(message = "enabled 不能为空") Boolean enabled,
        Map<String, Object> config) {
}

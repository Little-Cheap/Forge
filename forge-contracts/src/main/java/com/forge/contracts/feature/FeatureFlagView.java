package com.forge.contracts.feature;

import java.time.OffsetDateTime;

/** cp.feature_flag 视图。开关按租户隔离，支持按租户灰度。 */
public record FeatureFlagView(
        String key,
        boolean enabled,
        Object config,
        OffsetDateTime updatedAt) {
}

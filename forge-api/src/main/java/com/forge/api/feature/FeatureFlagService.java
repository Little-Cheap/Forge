package com.forge.api.feature;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.feature.FeatureFlagView;
import com.forge.contracts.feature.UpsertFeatureFlagRequest;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 功能开关读写。P0 用 cp.feature_flag 支持按租户灰度。 */
@Service
public class FeatureFlagService {

    private static final Pattern KEY_PATTERN = Pattern.compile("^[a-z][a-z0-9._-]{1,63}$");

    private final FeatureFlagMapper mapper;
    private final ObjectMapper objectMapper;

    public FeatureFlagService(FeatureFlagMapper mapper, ObjectMapper objectMapper) {
        this.mapper = mapper;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public List<FeatureFlagView> list() {
        UUID tenantId = TenantContextHolder.require().tenantId();
        return mapper.list(tenantId).stream().map(this::toView).toList();
    }

    @Transactional(readOnly = true)
    public FeatureFlagView get(String key) {
        UUID tenantId = TenantContextHolder.require().tenantId();
        Map<String, Object> row = mapper.find(tenantId, key);
        if (row == null) {
            throw ForgeException.notFound("FEATURE_FLAG_NOT_FOUND", "功能开关不存在: " + key);
        }
        return toView(row);
    }

    @Transactional
    public FeatureFlagView upsert(String key, UpsertFeatureFlagRequest request) {
        UUID tenantId = TenantContextHolder.require().tenantId();
        validateKey(key);
        String config = writeJson(request.config() == null ? Map.of() : request.config());
        mapper.upsert(tenantId, key, request.enabled(), config);
        return toView(mapper.find(tenantId, key));
    }

    @Transactional
    public void delete(String key) {
        UUID tenantId = TenantContextHolder.require().tenantId();
        validateKey(key);
        if (mapper.delete(tenantId, key) == 0) {
            throw ForgeException.notFound("FEATURE_FLAG_NOT_FOUND", "功能开关不存在: " + key);
        }
    }

    private void validateKey(String key) {
        if (key == null || !KEY_PATTERN.matcher(key).matches()) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                    "开关 key 需匹配 ^[a-z][a-z0-9._-]{1,63}$");
        }
    }

    private FeatureFlagView toView(Map<String, Object> row) {
        return new FeatureFlagView(
                String.valueOf(row.get("key")),
                Boolean.TRUE.equals(row.get("enabled")),
                readJson((String) row.get("config")),
                toOffsetDateTime(row.get("updated_at")));
    }

    private OffsetDateTime toOffsetDateTime(Object value) {
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime;
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant().atOffset(ZoneOffset.UTC);
        }
        return null;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "config 不是合法 JSON");
        }
    }

    private Object readJson(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (JsonProcessingException ex) {
            return Map.of();
        }
    }
}

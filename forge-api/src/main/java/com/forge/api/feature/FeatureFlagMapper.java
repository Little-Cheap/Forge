package com.forge.api.feature;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * cp.feature_flag 访问。显式 SQL + jsonb 文本转换，避免驱动对 jsonb 参数类型的歧义。
 */
@Mapper
public interface FeatureFlagMapper {

    @Select("""
            SELECT key, enabled, config::text AS config, updated_at
              FROM cp.feature_flag
             WHERE tenant_id = #{tenantId}
             ORDER BY key
            """)
    List<Map<String, Object>> list(@Param("tenantId") UUID tenantId);

    @Select("""
            SELECT key, enabled, config::text AS config, updated_at
              FROM cp.feature_flag
             WHERE tenant_id = #{tenantId} AND key = #{key}
            """)
    Map<String, Object> find(@Param("tenantId") UUID tenantId, @Param("key") String key);

    @Insert("""
            INSERT INTO cp.feature_flag (key, tenant_id, enabled, config, created_at, updated_at)
            VALUES (#{key}, #{tenantId}, #{enabled}, CAST(#{config} AS jsonb), now(), now())
            ON CONFLICT (key, tenant_id) DO UPDATE
               SET enabled = EXCLUDED.enabled,
                   config = EXCLUDED.config,
                   updated_at = now()
            """)
    int upsert(@Param("tenantId") UUID tenantId,
               @Param("key") String key,
               @Param("enabled") boolean enabled,
               @Param("config") String config);

    @Delete("DELETE FROM cp.feature_flag WHERE tenant_id = #{tenantId} AND key = #{key}")
    int delete(@Param("tenantId") UUID tenantId, @Param("key") String key);
}

package com.forge.api.tenant;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface TenantMapper extends BaseMapper<TenantEntity> {

    /** 显式 SQL 便于审计变更；uuid 映射由全局 UuidTypeHandler 处理。 */
    @Select("""
            SELECT id, code, name, status, isolation_level, region, plan,
                   created_at, updated_at, deleted_at
              FROM cp.tenant
             WHERE id = #{tenantId}
            """)
    TenantEntity findById(@Param("tenantId") UUID tenantId);
}

package com.forge.api.member;

import com.forge.contracts.identity.MemberView;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 租户成员目录，仅通过内部接口暴露给运行时选择工单处理人。 */
@Mapper
public interface MemberMapper {

    @Select("""
            SELECT id, display_name, email, status
              FROM cp."user"
             WHERE tenant_id = #{tenantId}
               AND status = 'active'
             ORDER BY display_name, id
            """)
    @ConstructorArgs({
            @Arg(column = "id", javaType = UUID.class),
            @Arg(column = "display_name", javaType = String.class),
            @Arg(column = "email", javaType = String.class),
            @Arg(column = "status", javaType = String.class)
    })
    List<MemberView> listActive(@Param("tenantId") UUID tenantId);
}

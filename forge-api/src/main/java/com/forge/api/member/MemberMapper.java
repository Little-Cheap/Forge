package com.forge.api.member;

import com.forge.contracts.identity.MemberView;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 租户成员目录，仅通过内部接口暴露给运行时与渠道网关。 */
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

    /**
     * 按工号 &gt; 邮箱 &gt; 手机号优先级匹配租户内活跃成员。
     * 三个条件都为空时 SQL 不会命中，由服务层提前拒绝。
     */
    @Select("""
            <script>
            SELECT id, display_name, email, phone, employee_id, status
              FROM cp."user"
             WHERE tenant_id = #{tenantId}
               AND status = 'active'
               AND (
                 <trim prefixOverrides="OR">
                   <if test="employeeId != null and employeeId != ''">
                     employee_id = #{employeeId}
                   </if>
                   <if test="email != null and email != ''">
                     OR lower(email) = lower(#{email})
                   </if>
                   <if test="phone != null and phone != ''">
                     OR phone = #{phone}
                   </if>
                 </trim>
               )
             ORDER BY CASE
                        <if test="employeeId != null and employeeId != ''">
                          WHEN employee_id = #{employeeId} THEN 0
                        </if>
                        <if test="email != null and email != ''">
                          WHEN lower(email) = lower(#{email}) THEN 1
                        </if>
                        ELSE 2
                      END,
                      id
             LIMIT 1
            </script>
            """)
    @ConstructorArgs({
            @Arg(column = "id", javaType = UUID.class),
            @Arg(column = "display_name", javaType = String.class),
            @Arg(column = "email", javaType = String.class),
            @Arg(column = "phone", javaType = String.class),
            @Arg(column = "employee_id", javaType = String.class),
            @Arg(column = "status", javaType = String.class)
    })
    MemberIdentityRow findIdentity(@Param("tenantId") UUID tenantId,
                                   @Param("employeeId") String employeeId,
                                   @Param("email") String email,
                                   @Param("phone") String phone);

    @Select("""
            SELECT id, display_name, email, phone, employee_id, status
              FROM cp."user"
             WHERE tenant_id = #{tenantId} AND id = #{id}
            """)
    @ConstructorArgs({
            @Arg(column = "id", javaType = UUID.class),
            @Arg(column = "display_name", javaType = String.class),
            @Arg(column = "email", javaType = String.class),
            @Arg(column = "phone", javaType = String.class),
            @Arg(column = "employee_id", javaType = String.class),
            @Arg(column = "status", javaType = String.class)
    })
    MemberIdentityRow findById(@Param("tenantId") UUID tenantId, @Param("id") UUID id);

    @Select("""
            SELECT r.key
              FROM cp.role_binding rb
              JOIN cp.role r ON r.id = rb.role_id AND r.tenant_id = rb.tenant_id
             WHERE rb.tenant_id = #{tenantId}
               AND rb.subject_type = 'user'
               AND rb.subject_id = #{subjectId}
             ORDER BY r.key
            """)
    List<String> listRoleKeys(@Param("tenantId") UUID tenantId, @Param("subjectId") String subjectId);
}

package com.forge.api.auth;

import java.util.UUID;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 登录身份查询：所有语句都在显式租户上下文内执行，由 RLS 兜底禁止跨租户。 */
@Mapper
public interface AuthUserMapper {

    @Select("""
            SELECT id, idp_subject, email, display_name, password_hash, status
              FROM cp."user"
             WHERE tenant_id = #{tenantId}
               AND lower(email) = lower(#{email})
             LIMIT 1
            """)
    @ConstructorArgs({
            @Arg(column = "id", javaType = UUID.class),
            @Arg(column = "idp_subject", javaType = String.class),
            @Arg(column = "email", javaType = String.class),
            @Arg(column = "display_name", javaType = String.class),
            @Arg(column = "password_hash", javaType = String.class),
            @Arg(column = "status", javaType = String.class)
    })
    AuthUserRow findByEmail(@Param("tenantId") UUID tenantId, @Param("email") String email);

    @Select("""
            SELECT id, idp_subject, email, display_name, password_hash, status
              FROM cp."user"
             WHERE tenant_id = #{tenantId}
               AND idp_subject = #{subject}
             LIMIT 1
            """)
    @ConstructorArgs({
            @Arg(column = "id", javaType = UUID.class),
            @Arg(column = "idp_subject", javaType = String.class),
            @Arg(column = "email", javaType = String.class),
            @Arg(column = "display_name", javaType = String.class),
            @Arg(column = "password_hash", javaType = String.class),
            @Arg(column = "status", javaType = String.class)
    })
    AuthUserRow findByIdpSubject(@Param("tenantId") UUID tenantId, @Param("subject") String subject);

    @Select("""
            SELECT id, idp_subject, email, display_name, password_hash, status
              FROM cp."user"
             WHERE tenant_id = #{tenantId} AND id = #{id}
            """)
    @ConstructorArgs({
            @Arg(column = "id", javaType = UUID.class),
            @Arg(column = "idp_subject", javaType = String.class),
            @Arg(column = "email", javaType = String.class),
            @Arg(column = "display_name", javaType = String.class),
            @Arg(column = "password_hash", javaType = String.class),
            @Arg(column = "status", javaType = String.class)
    })
    AuthUserRow findById(@Param("tenantId") UUID tenantId, @Param("id") UUID id);

    @Update("""
            UPDATE cp."user" SET last_login_at = now(), updated_at = now()
             WHERE tenant_id = #{tenantId} AND id = #{id}
            """)
    int touchLastLogin(@Param("tenantId") UUID tenantId, @Param("id") UUID id);

    @Insert("""
            INSERT INTO cp."user" (id, tenant_id, idp_subject, email, display_name, status)
            VALUES (#{id}, #{tenantId}, #{subject}, #{email}, #{displayName}, 'active')
            """)
    int insertUser(@Param("id") UUID id, @Param("tenantId") UUID tenantId,
                   @Param("subject") String subject, @Param("email") String email,
                   @Param("displayName") String displayName);

    @Select("""
            SELECT id FROM cp.role WHERE tenant_id = #{tenantId} AND key = #{key} LIMIT 1
            """)
    UUID findRoleId(@Param("tenantId") UUID tenantId, @Param("key") String key);

    @Insert("""
            INSERT INTO cp.role_binding (id, tenant_id, subject_type, subject_id, role_id, scope_type)
            VALUES (#{id}, #{tenantId}, 'user', #{subjectId}, #{roleId}, 'tenant')
            """)
    int bindRole(@Param("id") UUID id, @Param("tenantId") UUID tenantId,
                 @Param("subjectId") String subjectId, @Param("roleId") UUID roleId);
}

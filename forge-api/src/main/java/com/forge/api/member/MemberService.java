package com.forge.api.member;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.identity.ChannelMemberView;
import com.forge.contracts.identity.MemberView;
import com.forge.contracts.identity.ResolveMemberRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 读取当前租户的活跃成员；RLS 保证不会跨租户返回数据。 */
@Service
public class MemberService {

    private final MemberMapper memberMapper;

    public MemberService(MemberMapper memberMapper) {
        this.memberMapper = memberMapper;
    }

    @Transactional(readOnly = true)
    public List<MemberView> listActive() {
        return memberMapper.listActive(TenantContextHolder.require().tenantId());
    }

    /**
     * 渠道身份映射：按工号 &gt; 邮箱 &gt; 手机号匹配租户内活跃用户，并返回平台角色。
     * 任何字段都只在服务端使用，不写日志、不返回给渠道。
     */
    @Transactional(readOnly = true)
    public ChannelMemberView resolve(ResolveMemberRequest request) {
        if (request == null || request.isEmpty()) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                    "工号、邮箱、手机号至少提供一个");
        }
        UUID tenantId = TenantContextHolder.require().tenantId();
        MemberIdentityRow row = memberMapper.findIdentity(tenantId,
                trimToNull(request.employeeId()), trimToNull(request.email()), trimToNull(request.phone()));
        if (row == null) {
            throw ForgeException.notFound(ErrorCodes.MEMBER_NOT_FOUND,
                    "未找到可匹配的平台用户，请联系管理员检查工号、邮箱或手机号");
        }
        List<String> roles = memberMapper.listRoleKeys(tenantId, row.id().toString());
        return new ChannelMemberView(row.id(), row.displayName(), row.email(), row.status(),
                roles == null ? List.of() : List.copyOf(roles), matchedBy(row, request));
    }

    /** 按平台用户 ID 读取渠道映射信息（角色实时读取），供渠道网关校验已绑定用户状态。 */
    @Transactional(readOnly = true)
    public ChannelMemberView getChannelMember(UUID userId) {
        UUID tenantId = TenantContextHolder.require().tenantId();
        MemberIdentityRow row = memberMapper.findById(tenantId, userId);
        if (row == null) {
            throw ForgeException.notFound(ErrorCodes.MEMBER_NOT_FOUND, "成员不存在或已停用");
        }
        List<String> roles = memberMapper.listRoleKeys(tenantId, row.id().toString());
        return new ChannelMemberView(row.id(), row.displayName(), row.email(), row.status(),
                roles == null ? List.of() : List.copyOf(roles), "id");
    }

    private static String matchedBy(MemberIdentityRow row, ResolveMemberRequest request) {        if (notBlank(request.employeeId()) && request.employeeId().equals(row.employeeId())) {
            return "employee_id";
        }
        if (notBlank(request.email()) && row.email() != null
                && row.email().equalsIgnoreCase(request.email())) {
            return "email";
        }
        return "phone";
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}

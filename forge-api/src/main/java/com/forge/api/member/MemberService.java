package com.forge.api.member;

import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.identity.MemberView;
import java.util.List;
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
}

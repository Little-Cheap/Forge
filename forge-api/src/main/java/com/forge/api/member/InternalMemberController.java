package com.forge.api.member;

import com.forge.contracts.identity.MemberView;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部成员目录。调用方必须携带 X-Forge-Internal-Token 与 X-Forge-Tenant，
 * 由 WebConfig 的拦截器统一校验；只返回显示名与邮箱，不含角色和凭据。
 */
@RestController
@RequestMapping("/internal/v1/members")
public class InternalMemberController {

    private final MemberService memberService;

    public InternalMemberController(MemberService memberService) {
        this.memberService = memberService;
    }

    @GetMapping
    public List<MemberView> list() {
        return memberService.listActive();
    }
}

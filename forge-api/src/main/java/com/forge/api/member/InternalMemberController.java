package com.forge.api.member;

import com.forge.contracts.identity.ChannelMemberView;
import com.forge.contracts.identity.MemberView;
import com.forge.contracts.identity.ResolveMemberRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部成员目录。调用方必须携带 X-Forge-Internal-Token 与 X-Forge-Tenant，
 * 由 WebConfig 的拦截器统一校验；列表只返回显示名与邮箱，解析接口额外返回平台角色。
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

    /** 飞书渠道身份匹配：工号 &gt; 邮箱 &gt; 手机号。 */
    @PostMapping("/resolve")
    public ChannelMemberView resolve(@Valid @RequestBody ResolveMemberRequest request) {
        return memberService.resolve(request);
    }

    /** 已绑定用户的实时角色与状态，渠道卡片按钮据此转发角色，权限仍由运行时校验。 */
    @GetMapping("/{id}")
    public ChannelMemberView get(@PathVariable UUID id) {
        return memberService.getChannelMember(id);
    }
}

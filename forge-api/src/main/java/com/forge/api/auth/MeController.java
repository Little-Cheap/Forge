package com.forge.api.auth;

import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.identity.MeResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 当前身份与租户。身份来自已校验的会话 Cookie，不再读取开发请求头。 */
@RestController
@RequestMapping("/api/v1")
public class MeController {

    private final CurrentIdentityService identityService;

    public MeController(CurrentIdentityService identityService) {
        this.identityService = identityService;
    }

    @GetMapping("/me")
    public MeResponse me() {
        return identityService.current(TenantContextHolder.require());
    }
}

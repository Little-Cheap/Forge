package com.forge.api.auth;

import com.forge.api.tenant.TenantService;
import com.forge.common.config.ForgeProperties;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.identity.MeResponse;
import com.forge.contracts.tenant.TenantView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 当前身份与租户。M0 的身份来自 dev 请求头，M1 换成 OIDC JWT 声明。 */
@RestController
@RequestMapping("/api/v1")
public class MeController {

    private final TenantService tenantService;
    private final ForgeProperties properties;

    public MeController(TenantService tenantService, ForgeProperties properties) {
        this.tenantService = tenantService;
        this.properties = properties;
    }

    @GetMapping("/me")
    public MeResponse me() {
        TenantContext context = TenantContextHolder.require();
        TenantView tenant = tenantService.getCurrentTenant(context.tenantId());
        return new MeResponse(tenant.id(), tenant.code(), tenant.name(), context.userId(),
                context.roles(), context.scopes(), properties.env(), properties.auth().mode().name());
    }
}

package com.forge.api.auth;

import com.forge.api.tenant.TenantService;
import com.forge.common.config.ForgeProperties;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.identity.MeResponse;
import com.forge.contracts.tenant.TenantView;
import org.springframework.stereotype.Service;

/** 组装当前身份视图，供 /me 与登录响应复用。 */
@Service
public class CurrentIdentityService {

    private final TenantService tenantService;
    private final ForgeProperties properties;

    public CurrentIdentityService(TenantService tenantService, ForgeProperties properties) {
        this.tenantService = tenantService;
        this.properties = properties;
    }

    public MeResponse current(TenantContext context) {
        TenantView tenant = tenantService.getCurrentTenant(context.tenantId());
        return new MeResponse(
                tenant.id(),
                tenant.code(),
                tenant.name(),
                context.userId(),
                context.displayName(),
                context.email(),
                context.roles(),
                context.scopes(),
                properties.env(),
                properties.auth().mode().name(),
                context.authMethod());
    }
}

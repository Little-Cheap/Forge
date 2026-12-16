package com.forge.api.tenant;

import com.forge.api.auth.AdminRoles;
import com.forge.common.audit.Audited;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.tenant.TenantView;
import com.forge.contracts.tenant.UpdateTenantRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 租户接口。P0 只暴露当前租户，创建与平台跨租户操作在 M1 提供。 */
@RestController
@RequestMapping("/api/v1/tenants")
public class TenantController {

    private final TenantService tenantService;

    public TenantController(TenantService tenantService) {
        this.tenantService = tenantService;
    }

    @GetMapping
    public List<TenantView> list() {
        TenantView current = tenantService.getCurrentTenant(
                com.forge.common.tenant.TenantContextHolder.require().tenantId());
        return List.of(current);
    }

    @GetMapping("/{id}")
    public TenantView get(@PathVariable UUID id) {
        return tenantService.getCurrentTenant(id);
    }

    @PatchMapping("/{id}")
    @Audited(action = "tenant.update", resourceType = "tenant")
    public TenantView update(@PathVariable UUID id, @Valid @RequestBody UpdateTenantRequest request) {
        AdminRoles.requireTenantAdmin(TenantContextHolder.require());
        return tenantService.update(id, request);
    }
}

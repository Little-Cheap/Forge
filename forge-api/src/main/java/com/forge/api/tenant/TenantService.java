package com.forge.api.tenant;

import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.tenant.TenantView;
import com.forge.contracts.tenant.UpdateTenantRequest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 租户读取与更新。跨租户访问由 RLS 直接过滤为空，对外统一 404。 */
@Service
public class TenantService {

    private final TenantMapper tenantMapper;

    public TenantService(TenantMapper tenantMapper) {
        this.tenantMapper = tenantMapper;
    }

    @Transactional(readOnly = true)
    public TenantView getCurrentTenant(UUID tenantId) {
        TenantContextHolder.require();
        TenantEntity entity = tenantMapper.findById(tenantId);
        if (entity == null || entity.getDeletedAt() != null) {
            throw ForgeException.notFound("TENANT_NOT_FOUND", "租户不存在");
        }
        return toView(entity);
    }

    @Transactional
    public TenantView update(UUID tenantId, UpdateTenantRequest request) {
        TenantContextHolder.require();
        TenantEntity entity = tenantMapper.findById(tenantId);
        if (entity == null || entity.getDeletedAt() != null) {
            throw ForgeException.notFound("TENANT_NOT_FOUND", "租户不存在");
        }
        if (request.name() != null) {
            entity.setName(request.name());
        }
        if (request.status() != null) {
            entity.setStatus(request.status());
        }
        entity.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
        tenantMapper.updateById(entity);
        return toView(entity);
    }

    private TenantView toView(TenantEntity entity) {
        return new TenantView(entity.getId(), entity.getCode(), entity.getName(), entity.getStatus(),
                entity.getIsolationLevel(), entity.getRegion(), entity.getPlan(),
                entity.getCreatedAt(), entity.getUpdatedAt());
    }
}

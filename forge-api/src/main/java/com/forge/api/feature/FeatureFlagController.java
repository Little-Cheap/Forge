package com.forge.api.feature;

import com.forge.api.auth.AdminRoles;
import com.forge.common.audit.Audited;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.feature.FeatureFlagView;
import com.forge.contracts.feature.UpsertFeatureFlagRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 基础配置管理：功能开关（按租户隔离）。 */
@RestController
@RequestMapping("/api/v1/feature-flags")
public class FeatureFlagController {

    private final FeatureFlagService featureFlagService;

    public FeatureFlagController(FeatureFlagService featureFlagService) {
        this.featureFlagService = featureFlagService;
    }

    @GetMapping
    public List<FeatureFlagView> list() {
        AdminRoles.requireTenantAdmin(TenantContextHolder.require());
        return featureFlagService.list();
    }

    @GetMapping("/{key}")
    public FeatureFlagView get(@PathVariable String key) {
        AdminRoles.requireTenantAdmin(TenantContextHolder.require());
        return featureFlagService.get(key);
    }

    @PutMapping("/{key}")
    @Audited(action = "feature.flag.update", resourceType = "feature_flag", resourceIdArg = 0)
    public FeatureFlagView upsert(@PathVariable String key,
                                  @Valid @RequestBody UpsertFeatureFlagRequest request) {
        AdminRoles.requireTenantAdmin(TenantContextHolder.require());
        return featureFlagService.upsert(key, request);
    }

    @DeleteMapping("/{key}")
    @Audited(action = "feature.flag.delete", resourceType = "feature_flag", resourceIdArg = 0)
    public ResponseEntity<Void> delete(@PathVariable String key) {
        AdminRoles.requireTenantAdmin(TenantContextHolder.require());
        featureFlagService.delete(key);
        return ResponseEntity.noContent().build();
    }
}

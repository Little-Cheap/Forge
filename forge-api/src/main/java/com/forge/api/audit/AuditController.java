package com.forge.api.audit;

import com.forge.api.auth.AdminRoles;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.audit.AuditLogView;
import com.forge.contracts.common.PageResponse;
import java.time.OffsetDateTime;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 审计查询。仅返回当前租户；跨租户查询在 M1 通过平台角色与双人审批提供。 */
@RestController
@RequestMapping("/api/v1/audit-logs")
public class AuditController {

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping
    public PageResponse<AuditLogView> list(
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String actorId,
            @RequestParam(required = false) String resourceType,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String pageToken) {
        AdminRoles.requireAuditReader(TenantContextHolder.require());
        return auditService.query(TenantContextHolder.require().tenantId(), action, actorId, resourceType,
                from, to, pageSize, pageToken);
    }
}

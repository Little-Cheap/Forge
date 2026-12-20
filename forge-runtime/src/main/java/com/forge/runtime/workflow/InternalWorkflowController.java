package com.forge.runtime.workflow;

import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.forge.common.web.RequestContextHolder;
import com.forge.contracts.workflow.WorkflowDtos.ChannelEventRequest;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerRequest;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerResult;
import jakarta.validation.Valid;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 工作流内部触发接口：供 forge-api（Webhook 验签后）与渠道事件/定时调度调用。
 * 需要内部令牌与显式租户头，数据访问仍在 RLS 上下文中执行。
 */
@RestController
@RequestMapping("/internal/v1")
public class InternalWorkflowController {

    private final WorkflowRunService runService;
    private final ForgeProperties properties;

    public InternalWorkflowController(WorkflowRunService runService, ForgeProperties properties) {
        this.runService = runService;
        this.properties = properties;
    }

    @PostMapping("/workflows/{workflowId}:trigger")
    public Mono<ResponseEntity<WorkflowTriggerResult>> trigger(
            @PathVariable UUID workflowId,
            @RequestHeader("X-Forge-Internal-Token") String token,
            @RequestHeader("X-Forge-Tenant") String tenantHeader,
            @RequestHeader(value = "X-Forge-User", required = false) String userHeader,
            @RequestHeader(value = "X-Forge-Roles", required = false) String rolesHeader,
            @Valid @RequestBody WorkflowTriggerRequest request) {
        requireToken(token);
        TenantContext tenant = tenantContext(tenantHeader, parseUuid(userHeader), rolesHeader);
        return Mono.fromSupplier(() -> {
                    WorkflowTriggerResult result = runService.triggerInternal(tenant, workflowId, request);
                    return ResponseEntity.status(result.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                            .body(result);
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    @PostMapping("/workflows/channel-events")
    public Mono<List<WorkflowTriggerResult>> channelEvent(
            @RequestHeader("X-Forge-Internal-Token") String token,
            @RequestHeader("X-Forge-Tenant") String tenantHeader,
            @RequestHeader(value = "X-Forge-User", required = false) String userHeader,
            @RequestHeader(value = "X-Forge-Roles", required = false) String rolesHeader,
            @Valid @RequestBody ChannelEventRequest request) {
        requireToken(token);
        TenantContext tenant = tenantContext(tenantHeader, parseUuid(userHeader), rolesHeader);
        return Mono.fromSupplier(() -> runService.onChannelEvent(tenant, request))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @PostMapping("/workflows/schedules:run-due")
    public Mono<Map<String, Object>> runDue(
            @RequestHeader("X-Forge-Internal-Token") String token,
            @RequestHeader("X-Forge-Tenant") String tenantHeader) {
        requireToken(token);
        TenantContext tenant = tenantContext(tenantHeader, null, null);
        return Mono.fromSupplier(() -> {
                    List<WorkflowTriggerResult> results = runService.runDueSchedules(tenant);
                    long created = results.stream().filter(WorkflowTriggerResult::created).count();
                    return Map.<String, Object>of("created", created, "matched", results.size());
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    private void requireToken(String token) {
        if (token == null || !properties.internal().token().equals(token)) {
            throw ForgeException.unauthorized("内部接口令牌缺失或不匹配");
        }
    }

    private TenantContext tenantContext(String tenantHeader, UUID userId, String rolesHeader) {
        UUID tenantId;
        try {
            tenantId = UUID.fromString(tenantHeader);
        } catch (RuntimeException ex) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "X-Forge-Tenant 必须是合法 UUID");
        }
        Set<String> roles = rolesHeader == null || rolesHeader.isBlank()
                ? Set.of()
                : Arrays.stream(rolesHeader.split(","))
                        .map(String::trim)
                        .filter(role -> !role.isEmpty())
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        return new TenantContext(tenantId, userId, null, roles, Set.of(), IsolationLevel.L0,
                RequestContextHolder.traceId());
    }

    private UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (RuntimeException ex) {
            return null;
        }
    }
}

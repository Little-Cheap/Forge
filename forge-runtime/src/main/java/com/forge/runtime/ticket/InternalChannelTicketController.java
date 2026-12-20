package com.forge.runtime.ticket;

import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.forge.common.web.RequestContextHolder;
import com.forge.contracts.workflow.WorkflowDtos.ChannelEventRequest;
import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.audit.AuditClient;
import com.forge.runtime.workflow.WorkflowRunService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.validation.Valid;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 渠道内部建单。仅接受持有内部令牌的渠道网关调用，租户与提交人由内部头显式传入；
 * 用户可见的建单接口保持不变，避免渠道绕过 web 入口的来源与权限约束。
 */
@RestController
@RequestMapping("/internal/v1/channel-tickets")
public class InternalChannelTicketController {

    private static final Logger log = LoggerFactory.getLogger(InternalChannelTicketController.class);

    private final TicketService ticketService;
    private final TicketChannelNotifier channelNotifier;
    private final AuditClient auditClient;
    private final ForgeProperties properties;
    private final WorkflowRunService workflowRunService;

    public InternalChannelTicketController(TicketService ticketService, TicketChannelNotifier channelNotifier,
                                           AuditClient auditClient, ForgeProperties properties,
                                           WorkflowRunService workflowRunService) {
        this.ticketService = ticketService;
        this.channelNotifier = channelNotifier;
        this.auditClient = auditClient;
        this.properties = properties;
        this.workflowRunService = workflowRunService;
    }

    @PostMapping
    public Mono<ResponseEntity<TicketView>> create(
            @RequestHeader("X-Forge-Internal-Token") String token,
            @RequestHeader("X-Forge-Tenant") String tenantHeader,
            @RequestHeader(value = "X-Forge-Roles", required = false) String rolesHeader,
            @Valid @RequestBody ChannelTicketRequest request) {
        if (!properties.internal().token().equals(token)) {
            return Mono.error(ForgeException.unauthorized("内部接口令牌缺失或不匹配"));
        }
        TenantContext tenant = tenantContext(tenantHeader, request.userId(), rolesHeader);
        AuditActor actor = new AuditActor(tenant, RequestContextHolder.requestId(),
                RequestContextHolder.traceId());
        return Mono.fromSupplier(() -> {
                    TicketView ticket = ticketService.createFromChannel(tenant, request);
                    auditClient.record(actor, "ticket.create", "ticket", ticket.id(),
                            Map.of("ticketNo", ticket.ticketNo(), "type", ticket.type(),
                                    "priority", ticket.priority(), "source", ticket.source(),
                                    "channel", true));
                    channelNotifier.notifyTicket(tenant, "ticket.created",
                            ticket.id() + ":created", ticket,
                            request.userId().toString(), ticket.requesterName(), null);
                    triggerChannelWorkflows(tenant, ticket);
                    return ResponseEntity.status(HttpStatus.CREATED).body(ticket);
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    /** 渠道建单事件触发已发布工作流；触发失败不影响建单，仅记录告警。 */
    private void triggerChannelWorkflows(TenantContext tenant, TicketView ticket) {
        try {
            Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put("ticketId", ticket.id());
            payload.put("ticketNo", ticket.ticketNo());
            payload.put("title", ticket.title());
            payload.put("type", ticket.type());
            payload.put("priority", ticket.priority());
            payload.put("source", ticket.source());
            payload.put("requesterId", ticket.requesterId() == null ? "" : ticket.requesterId().toString());
            String channel = ticket.source() == null || ticket.source().isBlank() ? "unknown"
                    : ticket.source();
            workflowRunService.onChannelEvent(tenant, new ChannelEventRequest(channel,
                    "ticket.created", ticket.id() + ":created", payload));
        } catch (RuntimeException ex) {
            log.warn("渠道建单事件触发工作流失败 ticketId={}：{}", ticket.id(), ex.getMessage());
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
}

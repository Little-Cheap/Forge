package com.forge.channel.notification;

import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.app.ChannelAppService;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.feishu.FeishuCardBuilder;
import com.forge.channel.identity.ChannelIdentityService;
import com.forge.channel.outbound.ChannelOutboundService;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.channel.ChannelTicketNotification;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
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
 * 运行时工单进展 → 飞书卡片。内部备注不会到达这里；通知按 eventKey 去重，
 * 只发给已绑定身份的提交人与处理人。
 */
@RestController
@RequestMapping("/internal/v1/channel-notifications")
public class ChannelNotificationController {

    private final ChannelAppService appService;
    private final ChannelIdentityService identityService;
    private final ChannelOutboundService outboundService;
    private final FeishuCardBuilder cardBuilder;
    private final ChannelAuditClient auditClient;
    private final ForgeProperties forgeProperties;
    private final com.forge.channel.config.ChannelProperties channelProperties;

    public ChannelNotificationController(ChannelAppService appService,
                                         ChannelIdentityService identityService,
                                         ChannelOutboundService outboundService,
                                         FeishuCardBuilder cardBuilder,
                                         ChannelAuditClient auditClient,
                                         ForgeProperties forgeProperties,
                                         com.forge.channel.config.ChannelProperties channelProperties) {
        this.appService = appService;
        this.identityService = identityService;
        this.outboundService = outboundService;
        this.cardBuilder = cardBuilder;
        this.auditClient = auditClient;
        this.forgeProperties = forgeProperties;
        this.channelProperties = channelProperties;
    }

    @PostMapping("/ticket")
    public Mono<ResponseEntity<Map<String, Object>>> ticket(
            @RequestHeader("X-Forge-Internal-Token") String token,
            @RequestHeader("X-Forge-Tenant") UUID tenantId,
            @RequestBody ChannelTicketNotification notification) {
        if (!forgeProperties.internal().token().equals(token)) {
            return Mono.error(ForgeException.unauthorized("内部接口令牌缺失或不匹配"));
        }
        return blocking(() -> {
            TenantContext tenant = new TenantContext(tenantId, null, null, Set.of(), Set.of(),
                    IsolationLevel.L0, null);
            ChannelAppConfig app = appService.findFirst(tenant).orElse(null);
            if (app == null || !app.enabled() || !app.hasCredentials()) {
                return ResponseEntity.status(HttpStatus.ACCEPTED)
                        .body(Map.of("accepted", 0, "reason", "channel_not_configured"));
            }
            Set<UUID> recipients = new LinkedHashSet<>();
            addRecipient(recipients, notification.requesterId());
            addRecipient(recipients, notification.assigneeId());
            if (notification.actorId() != null) {
                recipients.remove(parse(notification.actorId()));
            }
            int sent = 0;
            for (UUID userId : recipients) {
                var identity = identityService.findByUserId(tenant, app.id(), userId).orElse(null);
                if (identity == null) {
                    continue;
                }
                Map<String, Object> card = "ticket.created".equals(notification.eventType())
                        ? cardBuilder.ticketReceiptCard(snapshot(notification),
                        channelProperties.consoleBaseUrl())
                        : cardBuilder.ticketProgressCard(snapshot(notification),
                        notification.eventType(), notification.actorName(),
                        notification.publicComment(), channelProperties.consoleBaseUrl(),
                        String.valueOf(userId).equals(notification.requesterId()));
                String notifyKey = "ticket:" + notification.eventKey() + ":" + userId;
                boolean enqueued = outboundService.enqueueCard(tenant, app, identity.openId(),
                        "open_id", null, card, notifyKey,
                        "工单 " + notification.ticketNo() + " 有新的进展，请在 Forge 查看。");
                if (enqueued) {
                    sent += 1;
                }
            }
            auditClient.record(tenant, "system", "channel.notification.enqueued", "ticket",
                    notification.ticketId(),
                    Map.of("eventType", notification.eventType(), "recipients", sent));
            return ResponseEntity.status(HttpStatus.ACCEPTED)
                    .body(Map.of("accepted", sent));
        });
    }

    private void addRecipient(Set<UUID> recipients, String userId) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        try {
            recipients.add(UUID.fromString(userId));
        } catch (RuntimeException ignored) {
            // 非法用户 ID 不参与通知，运行时正常路径不会出现。
        }
    }

    private UUID parse(String value) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private com.forge.channel.message.ChannelRuntimeClient.TicketSnapshot snapshot(
            ChannelTicketNotification notification) {
        return new com.forge.channel.message.ChannelRuntimeClient.TicketSnapshot(
                notification.ticketId(), notification.ticketNo(), notification.title(),
                notification.status(), notification.priority(), notification.source(),
                notification.requesterId(), notification.requesterName(), notification.assigneeId(),
                notification.assigneeName(), notification.groupName(), notification.sessionId(),
                notification.occurredAt());
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}

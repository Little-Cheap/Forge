package com.forge.channel.notification;

import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.app.ChannelAppService;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.identity.ChannelIdentityService;
import com.forge.channel.outbound.ChannelOutboundService;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.channel.ChannelReportNotification;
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
 * 定时报表 → 飞书。复用既有出站队列与 notify_key 幂等：
 * 同一 run 重试不会重复发消息；接收人未绑定身份时计入未送达，由运行时记录失败并重试。
 */
@RestController
@RequestMapping("/internal/v1/channel-notifications")
public class ChannelReportNotificationController {

    private final ChannelAppService appService;
    private final ChannelIdentityService identityService;
    private final ChannelOutboundService outboundService;
    private final ChannelAuditClient auditClient;
    private final ForgeProperties forgeProperties;

    public ChannelReportNotificationController(ChannelAppService appService,
                                               ChannelIdentityService identityService,
                                               ChannelOutboundService outboundService,
                                               ChannelAuditClient auditClient,
                                               ForgeProperties forgeProperties) {
        this.appService = appService;
        this.identityService = identityService;
        this.outboundService = outboundService;
        this.auditClient = auditClient;
        this.forgeProperties = forgeProperties;
    }

    @PostMapping("/report")
    public Mono<ResponseEntity<Map<String, Object>>> report(
            @RequestHeader("X-Forge-Internal-Token") String token,
            @RequestHeader("X-Forge-Tenant") UUID tenantId,
            @RequestBody ChannelReportNotification notification) {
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
            int sent = 0;
            for (ChannelReportNotification.ReportRecipient recipient : notification.recipients()) {
                String receiveId;
                String receiveIdType;
                if ("user".equals(recipient.type())) {
                    UUID userId;
                    try {
                        userId = UUID.fromString(recipient.id());
                    } catch (RuntimeException ex) {
                        continue;
                    }
                    var identity = identityService.findByUserId(tenant, app.id(), userId).orElse(null);
                    if (identity == null) {
                        continue;
                    }
                    receiveId = identity.openId();
                    receiveIdType = "open_id";
                } else if ("chat".equals(recipient.type())) {
                    receiveId = recipient.id();
                    receiveIdType = "chat_id";
                } else {
                    continue;
                }
                String notifyKey = "report:" + notification.eventKey() + ":" + recipient.type()
                        + ":" + recipient.id();
                boolean enqueued = outboundService.enqueueText(tenant, app, receiveId, receiveIdType,
                        null, notification.summary(), notifyKey);
                if (enqueued) {
                    sent += 1;
                }
            }
            auditClient.record(tenant, "system", "channel.report.enqueued", "report",
                    notification.eventKey(), Map.of("title", notification.title(),
                            "recipients", notification.recipients().size(), "accepted", sent));
            Map<String, Object> body = sent > 0
                    ? Map.of("accepted", sent)
                    : Map.of("accepted", 0, "reason", "no_bound_recipient");
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(body);
        });
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}

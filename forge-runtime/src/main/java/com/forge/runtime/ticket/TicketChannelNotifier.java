package com.forge.runtime.ticket;

import com.forge.common.config.ForgeProperties;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.channel.ChannelTicketNotification;
import com.forge.runtime.config.ChannelGatewayProperties;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 工单进展通知：仅飞书来源的工单会触发，内部备注不进入渠道。
 *
 * <p>通知失败只告警，不回滚工单事务；渠道网关按 eventKey 做幂等，重复推送不会重复发卡。
 */
@Component
public class TicketChannelNotifier {

    private static final Logger log = LoggerFactory.getLogger(TicketChannelNotifier.class);

    private final WebClient webClient;
    private final ChannelGatewayProperties properties;
    private final ForgeProperties forgeProperties;

    public TicketChannelNotifier(ChannelGatewayProperties properties, ForgeProperties forgeProperties) {
        this.properties = properties;
        this.forgeProperties = forgeProperties;
        this.webClient = WebClient.builder().baseUrl(properties.baseUrl()).build();
    }

    public void notifyTicket(TenantContext tenant, String eventType, String eventKey, TicketView ticket,
                             String actorId, String actorName, String publicComment) {
        if (!properties.enabled() || ticket == null || ticket.source() == null
                || !ticket.source().startsWith("feishu")) {
            return;
        }
        ChannelTicketNotification notification = new ChannelTicketNotification(
                eventType, eventKey, ticket.id(), ticket.ticketNo(), ticket.title(), ticket.status(),
                ticket.priority(), ticket.source(), ticket.requesterId(), ticket.requesterName(),
                ticket.assigneeId(), ticket.assigneeName(), ticket.groupName(), ticket.sessionId(),
                actorId, actorName, publicComment, OffsetDateTime.now(ZoneOffset.UTC));
        webClient.post()
                .uri("/internal/v1/channel-notifications/ticket")
                .header("X-Forge-Internal-Token", forgeProperties.internal().token())
                .header("X-Forge-Tenant", tenant.tenantId().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(notification)
                .retrieve()
                .toBodilessEntity()
                .timeout(Duration.ofMillis(properties.timeoutMs()))
                .doOnError(error -> log.warn("工单渠道通知失败 ticket={} event={}：{}",
                        ticket.id(), eventType, error.getMessage()))
                .onErrorResume(error -> reactor.core.publisher.Mono.empty())
                .subscribe();
    }
}

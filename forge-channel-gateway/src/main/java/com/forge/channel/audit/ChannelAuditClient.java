package com.forge.channel.audit;

import com.forge.common.config.ForgeProperties;
import com.forge.common.tenant.TenantContext;
import com.forge.common.web.RequestContextHolder;
import com.forge.contracts.audit.AuditEventCommand;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 渠道网关审计投递。audit schema 归 forge-api 所有，这里只通过内部接口写入；
 * 内容仅含动作、资源与摘要，不记录消息正文、App Secret、Encrypt Key 或 Verification Token。
 */
@Component
public class ChannelAuditClient {

    private static final Logger log = LoggerFactory.getLogger(ChannelAuditClient.class);

    private final WebClient webClient;
    private final ForgeProperties forgeProperties;
    private final com.forge.channel.config.ChannelProperties channelProperties;

    public ChannelAuditClient(ForgeProperties forgeProperties,
                              com.forge.channel.config.ChannelProperties channelProperties) {
        this.forgeProperties = forgeProperties;
        this.channelProperties = channelProperties;
        this.webClient = WebClient.builder().baseUrl(channelProperties.apiBaseUrl()).build();
    }

    public void record(TenantContext tenant, String actorId, String action, String resourceType,
                       String resourceId, Map<String, Object> detail) {
        record(tenant, actorId, action, resourceType, resourceId, "success", null, detail);
    }

    public void record(TenantContext tenant, String actorId, String action, String resourceType,
                       String resourceId, String result, String reason, Map<String, Object> detail) {
        if (tenant == null || tenant.tenantId() == null) {
            return;
        }
        String actor = actorId == null || actorId.isBlank() ? "system" : actorId;
        AuditEventCommand event = new AuditEventCommand(
                tenant.tenantId(), OffsetDateTime.now(ZoneOffset.UTC), "service", actor,
                null, null, action, resourceType, resourceId, result, reason,
                null, null, RequestContextHolder.requestId(), RequestContextHolder.traceId(),
                null, null, detail == null ? Map.of() : detail);
        webClient.post()
                .uri("/internal/v1/audit/events")
                .header("X-Forge-Internal-Token", forgeProperties.internal().token())
                .header("X-Forge-Tenant", tenant.tenantId().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(List.of(event))
                .retrieve()
                .toBodilessEntity()
                .timeout(Duration.ofMillis(channelProperties.apiTimeoutMs()))
                .doOnError(error -> log.warn("渠道审计写入失败 action={} tenant={}：{}",
                        action, tenant.tenantId(), error.getMessage()))
                .onErrorResume(error -> reactor.core.publisher.Mono.empty())
                .subscribe();
    }
}

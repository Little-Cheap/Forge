package com.forge.runtime.audit;

import com.forge.common.config.ForgeProperties;
import com.forge.runtime.config.AuditClientProperties;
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
 * 通过 forge-api 内部接口写审计：审计 schema 归 forge-api 所有，运行时不自建审计表。
 *
 * <p>审计失败只记录告警，不影响业务事务（与 P0 审计切面一致的容错口径）。
 * 审计内容只含资源标识与摘要，不记录问题、答案或文档正文。
 */
@Component
public class AuditClient {

    private static final Logger log = LoggerFactory.getLogger(AuditClient.class);

    private final WebClient webClient;
    private final AuditClientProperties properties;
    private final ForgeProperties forgeProperties;

    public AuditClient(AuditClientProperties properties, ForgeProperties forgeProperties) {
        this.properties = properties;
        this.forgeProperties = forgeProperties;
        this.webClient = WebClient.builder().baseUrl(properties.baseUrl()).build();
    }

    public void record(AuditActor actor, String action, String resourceType, String resourceId,
                       Map<String, Object> detail) {
        record(actor, action, resourceType, resourceId, "success", null, detail);
    }

    public void record(AuditActor actor, String action, String resourceType, String resourceId,
                       String result, String reason, Map<String, Object> detail) {
        if (!properties.enabled()) {
            return;
        }
        AuditEventCommand event = new AuditEventCommand(
                actor.tenant().tenantId(),
                OffsetDateTime.now(ZoneOffset.UTC),
                "user",
                actor.tenant().userId() == null ? "unknown" : actor.tenant().userId().toString(),
                null,
                null,
                action,
                resourceType,
                resourceId,
                result,
                reason,
                null,
                null,
                actor.requestId(),
                actor.traceId(),
                null,
                null,
                detail == null ? Map.of() : detail);

        webClient.post()
                .uri("/internal/v1/audit/events")
                .header("X-Forge-Internal-Token", forgeProperties.internal().token())
                .header("X-Forge-Tenant", actor.tenant().tenantId().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(List.of(event))
                .retrieve()
                .toBodilessEntity()
                .timeout(Duration.ofMillis(properties.timeoutMs()))
                .doOnError(error -> log.warn("审计写入失败 action={} tenant={}：{}",
                        action, actor.tenant().tenantId(), error.getMessage()))
                .onErrorResume(error -> reactor.core.publisher.Mono.empty())
                .subscribe();
    }
}

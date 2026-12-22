package com.forge.runtime.workflow;

import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowDefinitionView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerMatchView;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

/**
 * 读取 forge-api 的已发布工作流定义、匹配渠道触发器、领取到期定时任务。
 * 运行时只拿已发布快照，不直连 cp schema，也不在运行时修改流程定义。
 */
@Component
public class WorkflowCatalogClient {

    private static final Logger log = LoggerFactory.getLogger(WorkflowCatalogClient.class);

    private final WebClient webClient;
    private final ForgeProperties forgeProperties;
    private final WorkflowProperties properties;

    public WorkflowCatalogClient(ForgeProperties forgeProperties, WorkflowProperties properties) {
        this.forgeProperties = forgeProperties;
        this.properties = properties;
        this.webClient = WebClient.builder().baseUrl(properties.apiBaseUrl()).build();
    }

    public WorkflowDefinitionView fetchDefinition(TenantContext tenant, UUID workflowId) {
        try {
            WorkflowDefinitionView definition = webClient.get()
                    .uri("/internal/v1/workflows/{id}/definition", workflowId)
                    .headers(headers -> internalHeaders(headers, tenant))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .bodyToMono(WorkflowDefinitionView.class)
                    .block(Duration.ofMillis(properties.catalogTimeoutMs()));
            if (definition == null) {
                throw unavailable("工作流定义返回为空");
            }
            return definition;
        } catch (ForgeException ex) {
            throw ex;
        } catch (WebClientResponseException ex) {
            if (ex.getStatusCode().value() == 404) {
                throw ForgeException.notFound("WORKFLOW_NOT_FOUND", "工作流不存在或尚未发布");
            }
            log.warn("读取工作流定义失败 workflowId={}：{}", workflowId, ex.getMessage());
            throw unavailable("无法读取工作流定义，请确认 forge-api 已启动");
        } catch (RuntimeException ex) {
            log.warn("读取工作流定义失败 workflowId={}：{}", workflowId, ex.getMessage());
            throw unavailable("无法读取工作流定义，请确认 forge-api 已启动");
        }
    }

    public List<WorkflowTriggerMatchView> matchChannelTriggers(TenantContext tenant, String channel,
                                                               String eventType) {
        try {
            List<WorkflowTriggerMatchView> matches = webClient.post()
                    .uri("/internal/v1/workflow-triggers:match")
                    .headers(headers -> internalHeaders(headers, tenant))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of("triggerType", "channel", "channel", channel,
                            "eventType", eventType))
                    .retrieve()
                    .bodyToFlux(WorkflowTriggerMatchView.class)
                    .collectList()
                    .block(Duration.ofMillis(properties.catalogTimeoutMs()));
            return matches == null ? List.of() : matches;
        } catch (ForgeException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("匹配渠道触发器失败 channel={} eventType={}：{}", channel, eventType,
                    ex.getMessage());
            throw unavailable("无法读取渠道触发器配置，请确认 forge-api 已启动");
        }
    }

    public List<WorkflowTriggerMatchView> claimDueSchedules(TenantContext tenant) {
        try {
            List<WorkflowTriggerMatchView> due = webClient.post()
                    .uri("/internal/v1/workflow-triggers/schedules:claim-due")
                    .headers(headers -> internalHeaders(headers, tenant))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of())
                    .retrieve()
                    .bodyToFlux(WorkflowTriggerMatchView.class)
                    .collectList()
                    .block(Duration.ofMillis(properties.catalogTimeoutMs()));
            return due == null ? List.of() : due;
        } catch (ForgeException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("领取到期定时工作流失败 tenant={}：{}", tenant.tenantId(), ex.getMessage());
            throw unavailable("无法领取到期定时工作流，请确认 forge-api 已启动");
        }
    }

    private void internalHeaders(org.springframework.http.HttpHeaders headers, TenantContext tenant) {
        headers.set("X-Forge-Internal-Token", forgeProperties.internal().token());
        headers.set("X-Forge-Tenant", tenant.tenantId().toString());
        if (tenant.userId() != null) {
            headers.set("X-Forge-User", tenant.userId().toString());
        }
    }

    private static ForgeException unavailable(String message) {
        return new ForgeException("WORKFLOW_CATALOG_UNAVAILABLE", HttpStatus.BAD_GATEWAY, message);
    }
}

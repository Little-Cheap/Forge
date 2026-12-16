package com.forge.runtime.run;

import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.agent.AgentDefinitionView;
import com.forge.contracts.team.TeamDefinitionView;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 读取 forge-api 的已发布 Agent / Team 定义。运行时只拿快照，不直连 cp schema，
 * 也不在运行时修改 Agent 配置。
 */
@Component
public class AgentCatalogClient {

    private static final Logger log = LoggerFactory.getLogger(AgentCatalogClient.class);

    private final WebClient webClient;
    private final ForgeProperties forgeProperties;
    private final RunProperties properties;

    public AgentCatalogClient(ForgeProperties forgeProperties, RunProperties properties) {
        this.forgeProperties = forgeProperties;
        this.properties = properties;
        this.webClient = WebClient.builder().baseUrl(properties.apiBaseUrl()).build();
    }

    public AgentDefinitionView fetchAgent(TenantContext tenant, UUID agentId) {
        try {
            AgentDefinitionView definition = webClient.get()
                    .uri("/internal/v1/agents/{id}/definition", agentId)
                    .headers(headers -> internalHeaders(headers, tenant))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .bodyToMono(AgentDefinitionView.class)
                    .block(Duration.ofMillis(properties.catalogTimeoutMs()));
            if (definition == null) {
                throw unavailable("Agent 定义返回为空");
            }
            return definition;
        } catch (ForgeException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("读取 Agent 定义失败 agentId={}：{}", agentId, ex.getMessage());
            throw unavailable("无法读取 Agent 定义，请确认 forge-api 已启动");
        }
    }

    public TeamDefinitionView fetchTeam(TenantContext tenant, UUID teamId) {
        try {
            TeamDefinitionView definition = webClient.get()
                    .uri("/internal/v1/teams/{id}/definition", teamId)
                    .headers(headers -> internalHeaders(headers, tenant))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .bodyToMono(TeamDefinitionView.class)
                    .block(Duration.ofMillis(properties.catalogTimeoutMs()));
            if (definition == null) {
                throw unavailable("团队定义返回为空");
            }
            return definition;
        } catch (ForgeException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("读取团队定义失败 teamId={}：{}", teamId, ex.getMessage());
            throw unavailable("无法读取团队定义，请确认 forge-api 已启动");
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
        return new ForgeException("AGENT_CATALOG_UNAVAILABLE", HttpStatus.BAD_GATEWAY, message);
    }
}

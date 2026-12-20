package com.forge.api.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerRequest;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerResult;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** 控制面触发运行时工作流：Webhook 验签通过后调用运行时内部接口创建 Run（不伪造执行成功）。 */
@Component
public class WorkflowRuntimeClient {

    private static final Logger log = LoggerFactory.getLogger(WorkflowRuntimeClient.class);

    private final RestClient client;
    private final ForgeProperties properties;
    private final ObjectMapper json;

    public WorkflowRuntimeClient(ForgeProperties properties, ObjectMapper json,
                                 @Value("${forge.workflow.runtime-base-url:http://localhost:8082}")
                                 String runtimeBaseUrl,
                                 @Value("${forge.workflow.runtime-timeout-ms:5000}") long timeoutMs) {
        this.properties = properties;
        this.json = json;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(Math.min(timeoutMs, 3000)));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));
        this.client = RestClient.builder().baseUrl(runtimeBaseUrl).requestFactory(factory).build();
    }

    public WorkflowTriggerResult trigger(TenantContext tenant, UUID workflowId,
                                         WorkflowTriggerRequest request) {
        try {
            WorkflowTriggerResult result = client.post()
                    .uri("/internal/v1/workflows/{workflowId}:trigger", workflowId)
                    .header("X-Forge-Internal-Token", properties.internal().token())
                    .header("X-Forge-Tenant", tenant.tenantId().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(WorkflowTriggerResult.class);
            if (result == null || result.run() == null) {
                throw new ForgeException("WORKFLOW_RUNTIME_UNAVAILABLE", HttpStatus.BAD_GATEWAY,
                        "运行时未返回工作流运行记录");
            }
            return result;
        } catch (ForgeException ex) {
            throw ex;
        } catch (RestClientResponseException ex) {
            log.warn("触发运行时工作流失败 workflowId={} status={} body={}", workflowId,
                    ex.getStatusCode().value(), ex.getResponseBodyAsString());
            JsonNode problem = readProblem(ex.getResponseBodyAsString());
            String code = problem.path("code").asText("WORKFLOW_RUNTIME_TRIGGER_FAILED");
            String detail = problem.path("detail").asText("运行时触发工作流失败");
            HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
            throw new ForgeException(code, status == null ? HttpStatus.BAD_GATEWAY : status, detail);
        } catch (RuntimeException ex) {
            log.warn("无法连接运行时触发工作流 workflowId={}：{}", workflowId, ex.getMessage());
            throw new ForgeException("WORKFLOW_RUNTIME_UNAVAILABLE", HttpStatus.BAD_GATEWAY,
                    "无法连接 forge-runtime，请确认运行时已启动");
        }
    }

    private JsonNode readProblem(String body) {
        try {
            JsonNode node = json.readTree(body == null ? "{}" : body);
            return node == null ? json.createObjectNode() : node;
        } catch (Exception ex) {
            return json.createObjectNode();
        }
    }
}

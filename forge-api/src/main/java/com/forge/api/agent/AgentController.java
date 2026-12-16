package com.forge.api.agent;

import com.forge.common.audit.Audited;
import com.forge.contracts.agent.AgentDetailView;
import com.forge.contracts.agent.AgentTemplateView;
import com.forge.contracts.agent.AgentView;
import com.forge.contracts.agent.CreateAgentBatchRequest;
import com.forge.contracts.agent.CreateAgentRequest;
import com.forge.contracts.agent.UpdateAgentRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent 工作室接口：模板、列表、手动创建、模板批量创建、详情与归档。
 * 所有写操作走审计切面；配置变更以版本为单位，不在原版本上原地修改。
 */
@RestController
@RequestMapping("/api/v1")
public class AgentController {

    private final AgentService agentService;

    public AgentController(AgentService agentService) {
        this.agentService = agentService;
    }

    @GetMapping("/agent-templates")
    public List<AgentTemplateView> templates() {
        return agentService.templates();
    }

    @GetMapping("/agents")
    public List<AgentView> list() {
        return agentService.list();
    }

    @PostMapping("/agents")
    @Audited(action = "agent.create", resourceType = "agent")
    public ResponseEntity<AgentDetailView> create(@Valid @RequestBody CreateAgentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(agentService.create(request));
    }

    @PostMapping("/agents/batch")
    @Audited(action = "agent.batch_create", resourceType = "agent")
    public ResponseEntity<List<AgentView>> batch(@Valid @RequestBody CreateAgentBatchRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(agentService.batchCreate(request));
    }

    @GetMapping("/agents/{agentId}")
    public AgentDetailView detail(@PathVariable UUID agentId) {
        return agentService.detail(agentId);
    }

    @PatchMapping("/agents/{agentId}")
    @Audited(action = "agent.update", resourceType = "agent")
    public AgentDetailView update(@PathVariable UUID agentId,
                                  @Valid @RequestBody UpdateAgentRequest request) {
        return agentService.update(agentId, request);
    }
}

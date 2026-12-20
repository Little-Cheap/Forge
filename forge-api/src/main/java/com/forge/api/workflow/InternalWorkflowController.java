package com.forge.api.workflow;

import com.forge.contracts.workflow.WorkflowDtos.WorkflowDefinitionView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerMatchView;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 运行时读取已发布工作流定义、匹配渠道触发器与领取到期定时任务的内部接口。
 * 令牌校验与显式租户头由 WebConfig 拦截器完成，数据访问仍受 RLS 约束。
 */
@RestController
@RequestMapping("/internal/v1")
public class InternalWorkflowController {

    private final WorkflowService service;

    public InternalWorkflowController(WorkflowService service) {
        this.service = service;
    }

    public record TriggerMatchRequest(String triggerType, String channel, String eventType) {
    }

    @GetMapping("/workflows/{workflowId}/definition")
    public WorkflowDefinitionView definition(@PathVariable UUID workflowId) {
        return service.definition(workflowId);
    }

    @PostMapping("/workflow-triggers:match")
    public List<WorkflowTriggerMatchView> match(@RequestBody TriggerMatchRequest request) {
        return service.matchTriggers(request.triggerType(), request.channel(), request.eventType());
    }

    @PostMapping("/workflow-triggers/schedules:claim-due")
    public List<WorkflowTriggerMatchView> claimDue() {
        return service.claimDueSchedules();
    }
}

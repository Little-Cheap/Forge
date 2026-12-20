package com.forge.api.workflow;

import com.forge.common.audit.Audited;
import com.forge.contracts.workflow.WorkflowDtos.CreateWorkflowRequest;
import com.forge.contracts.workflow.WorkflowDtos.CreateWorkflowVersionRequest;
import com.forge.contracts.workflow.WorkflowDtos.UpdateWorkflowRequest;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowDetailView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowValidationView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowVersionView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowView;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 流程编排接口：列表、创建、详情、草稿版本编辑、校验与发布。
 * 写操作走审计切面；发布后版本不可变。
 */
@RestController
@RequestMapping("/api/v1/workflows")
public class WorkflowController {

    private final WorkflowService service;

    public WorkflowController(WorkflowService service) {
        this.service = service;
    }

    @GetMapping
    public List<WorkflowView> list() {
        return service.list();
    }

    @PostMapping
    @Audited(action = "workflow.create", resourceType = "workflow")
    public ResponseEntity<WorkflowDetailView> create(@Valid @RequestBody CreateWorkflowRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(request));
    }

    @GetMapping("/{workflowId}")
    public WorkflowDetailView detail(@PathVariable UUID workflowId) {
        return service.detail(workflowId);
    }

    @PatchMapping("/{workflowId}")
    @Audited(action = "workflow.update", resourceType = "workflow")
    public WorkflowDetailView update(@PathVariable UUID workflowId,
                                     @Valid @RequestBody UpdateWorkflowRequest request) {
        return service.update(workflowId, request);
    }

    @PostMapping("/{workflowId}/versions")
    @Audited(action = "workflow.version.create", resourceType = "workflow")
    public ResponseEntity<WorkflowVersionView> createVersion(
            @PathVariable UUID workflowId,
            @Valid @RequestBody(required = false) CreateWorkflowVersionRequest request) {
        CreateWorkflowVersionRequest safe = request == null
                ? new CreateWorkflowVersionRequest(null, null) : request;
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(service.createVersion(workflowId, safe));
    }

    @PutMapping("/{workflowId}/versions/{version}")
    @Audited(action = "workflow.version.update", resourceType = "workflow")
    public WorkflowVersionView updateVersion(@PathVariable UUID workflowId, @PathVariable int version,
                                             @Valid @RequestBody CreateWorkflowVersionRequest request) {
        return service.updateVersion(workflowId, version, request);
    }

    @PostMapping("/{workflowId}/versions/{version}:validate")
    public WorkflowValidationView validate(@PathVariable UUID workflowId, @PathVariable int version) {
        return service.validateVersion(workflowId, version);
    }

    @PostMapping("/{workflowId}/versions/{version}:publish")
    @Audited(action = "workflow.version.publish", resourceType = "workflow")
    public WorkflowVersionView publish(@PathVariable UUID workflowId, @PathVariable int version) {
        return service.publishVersion(workflowId, version);
    }
}

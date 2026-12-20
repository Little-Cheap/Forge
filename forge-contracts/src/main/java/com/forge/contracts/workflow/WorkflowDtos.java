package com.forge.contracts.workflow;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/** P5 跨系统编排契约：流程定义、版本、触发器、运行轨迹与触发请求。 */
public final class WorkflowDtos {

    private WorkflowDtos() {
    }

    public record WorkflowTriggerView(
            String key,
            String type,
            Map<String, Object> config,
            String secretMasked,
            boolean enabled,
            OffsetDateTime nextRunAt,
            OffsetDateTime lastRunAt) {
    }

    public record WorkflowView(
            String id,
            String key,
            String name,
            String description,
            String status,
            Integer latestVersion,
            String latestVersionStatus,
            Integer publishedVersion,
            String publishedVersionId,
            List<WorkflowTriggerView> triggers,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record WorkflowVersionView(
            String id,
            String workflowId,
            int version,
            String status,
            Map<String, Object> spec,
            String specDigest,
            String changelog,
            String createdBy,
            OffsetDateTime createdAt,
            OffsetDateTime publishedAt,
            OffsetDateTime updatedAt,
            List<WorkflowTriggerView> triggers) {
    }

    public record WorkflowDetailView(WorkflowView workflow, List<WorkflowVersionView> versions) {
    }

    public record CreateWorkflowRequest(
            @NotBlank @Pattern(regexp = "^[a-z][a-z0-9-]{1,47}$",
                    message = "key 需以小写字母开头，仅含小写字母、数字与连字符") String key,
            @NotBlank @Size(max = 128) String name,
            @Size(max = 500) String description,
            @NotNull Map<String, Object> spec,
            @Size(max = 500) String changelog) {
    }

    public record CreateWorkflowVersionRequest(
            Map<String, Object> spec,
            @Size(max = 500) String changelog) {
    }

    public record UpdateWorkflowRequest(
            @Size(max = 128) String name,
            @Size(max = 500) String description,
            @Pattern(regexp = "^(active|archived)$", message = "status 仅支持 active/archived") String status) {
    }

    public record WorkflowIssue(String path, String message) {
    }

    public record WorkflowValidationView(boolean valid, List<WorkflowIssue> errors,
                                         List<WorkflowIssue> warnings) {
    }

    public record WorkflowDefinitionView(
            String workflowId,
            String workflowKey,
            String workflowName,
            String versionId,
            int version,
            String specDigest,
            Map<String, Object> spec,
            List<WorkflowTriggerView> triggers) {
    }

    public record WorkflowTriggerMatchView(
            String workflowId,
            String workflowKey,
            String workflowName,
            String versionId,
            int version,
            String triggerKey,
            String triggerType,
            Map<String, Object> config,
            String specDigest,
            Map<String, Object> spec,
            OffsetDateTime scheduledAt) {
    }

    public record WorkflowRunCreateRequest(
            @NotBlank String workflowId,
            Map<String, Object> input,
            @Size(max = 200) String idempotencyKey) {
    }

    public record WorkflowTriggerRequest(
            @NotBlank String triggerType,
            String triggerKey,
            @Size(max = 200) String idempotencyKey,
            Map<String, Object> payload,
            String requestedBy) {
    }

    public record ChannelEventRequest(
            @NotBlank String channel,
            @NotBlank String eventType,
            @NotBlank @Size(max = 200) String eventId,
            Map<String, Object> payload) {
    }

    public record WorkflowTriggerResult(WorkflowRunView run, boolean created) {
    }

    public record WorkflowWebhookResponse(
            String runId,
            String status,
            boolean created,
            boolean duplicate) {
    }

    public record WorkflowRunView(
            String id,
            String workflowId,
            String workflowKey,
            String workflowName,
            String workflowVersionId,
            int workflowVersion,
            String status,
            String triggerType,
            String triggerKey,
            String idempotencyKey,
            Map<String, Object> input,
            Map<String, Object> output,
            String errorCode,
            String errorMessage,
            String currentStepId,
            int attempt,
            int maxAttempts,
            boolean cancelRequested,
            String requestedBy,
            OffsetDateTime createdAt,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt,
            int turnCount,
            int stepCount) {
    }

    public record WorkflowTurnView(
            String id,
            int seq,
            String nodeId,
            String nodeType,
            String status,
            Map<String, Object> input,
            Map<String, Object> output,
            String error,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt) {
    }

    public record WorkflowStepView(
            String id,
            int turnSeq,
            int seq,
            String stepKey,
            String nodeId,
            String type,
            String status,
            int attempt,
            Map<String, Object> input,
            Map<String, Object> output,
            String error,
            Integer latencyMs,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt) {
    }

    public record WorkflowEventView(
            String id,
            long seq,
            String type,
            Map<String, Object> payload,
            OffsetDateTime createdAt) {
    }

    public record WorkflowCheckpointView(
            long seq,
            long stateVersion,
            OffsetDateTime createdAt) {
    }

    public record WorkflowRunDetailView(
            WorkflowRunView run,
            List<WorkflowTurnView> turns,
            List<WorkflowStepView> steps,
            List<WorkflowEventView> events,
            List<WorkflowCheckpointView> checkpoints) {
    }
}

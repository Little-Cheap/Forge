package com.forge.api.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.forge.api.workflow.WorkflowSpecValidator.Result;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WorkflowSpecValidatorTest {

    private final WorkflowSpecValidator validator = new WorkflowSpecValidator();

    private Map<String, Object> fullSpec() {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("variables", Map.of("greeting", "hi"));
        spec.put("triggers", List.of(
                Map.of("key", "manual", "type", "manual"),
                Map.of("key", "hook", "type", "webhook", "secret", "whsec_1234567890abcdef"),
                Map.of("key", "daily", "type", "schedule", "frequency", "daily", "hourOfDay", 9,
                        "timezone", "Asia/Shanghai"),
                Map.of("key", "ticket-event", "type", "channel", "channel", "feishu",
                        "eventType", "ticket.created")));
        spec.put("steps", List.of(
                Map.of("id", "s1", "type", "mcp_tool", "toolRef", "mcp.mock.echo",
                        "arguments", Map.of("message", "{{input.message}}"), "retries", 2,
                        "onError", "fail",
                        "compensation", Map.of("toolRef", "mcp.mock.echo",
                                "arguments", Map.of("message", "rollback"))),
                Map.of("id", "s2", "type", "condition",
                        "expression", "{{steps.s1.data.echo}} == \"high\"",
                        "then", "s3", "else", "s5"),
                Map.of("id", "s3", "type", "agent",
                        "targetId", "018f0000-0000-7000-8000-0000000000aa",
                        "goal", "总结 {{steps.s1.text}}", "timeoutSeconds", 120),
                Map.of("id", "s4", "type", "team",
                        "targetId", "018f0000-0000-7000-8000-0000000000bb",
                        "goal", "复核", "next", "s6"),
                Map.of("id", "s5", "type", "approval", "title", "人工确认",
                        "requiredApprovals", 1, "approverRoles", List.of("tenant_admin")),
                Map.of("id", "s6", "type", "wait", "seconds", 2)));
        return spec;
    }

    @Test
    void acceptsCompleteSpecAndNormalizesTriggers() {
        Result result = validator.validate(fullSpec(), Map.of());
        assertTrue(result.valid(), () -> result.errors().toString());
        assertEquals(4, result.triggers().size());
        assertEquals("manual", result.triggers().get(0).type());
        assertEquals("hmac", result.triggers().get(1).config().get("auth"));
        assertEquals(300, result.triggers().get(1).config().get("maxSkewSeconds"));
        assertEquals("Asia/Shanghai", result.triggers().get(2).config().get("timezone"));
        assertEquals("ticket.created", result.triggers().get(3).config().get("eventType"));
        assertFalse(result.warnings().isEmpty());
    }

    @Test
    void addsManualTriggerWhenTriggersMissing() {
        Map<String, Object> spec = Map.of("steps",
                List.of(Map.of("id", "s1", "type", "wait", "seconds", 1)));
        Result result = validator.validate(spec, Map.of());
        assertTrue(result.valid(), () -> result.errors().toString());
        assertEquals(1, result.triggers().size());
        assertEquals("manual", result.triggers().get(0).key());
    }

    @Test
    void rejectsWebhookWithoutSecretUnlessExisting() {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("triggers", List.of(Map.of("key", "hook", "type", "webhook")));
        spec.put("steps", List.of(Map.of("id", "s1", "type", "wait", "seconds", 1)));
        Result missing = validator.validate(spec, Map.of());
        assertFalse(missing.valid());
        assertTrue(missing.errors().stream().anyMatch(e -> e.path().endsWith(".secret")));

        Result existing = validator.validate(spec, Map.of("hook", true));
        assertTrue(existing.valid(), () -> existing.errors().toString());
    }

    @Test
    void rejectsCycleAndUnknownReferences() {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("steps", List.of(
                Map.of("id", "s1", "type", "wait", "seconds", 1, "next", "s2"),
                Map.of("id", "s2", "type", "condition", "expression", "true",
                        "then", "s1", "else", "missing")));
        Result result = validator.validate(spec, Map.of());
        assertFalse(result.valid());
        assertTrue(result.errors().stream().anyMatch(e -> e.message().contains("环")));
        assertTrue(result.errors().stream().anyMatch(e -> e.path().endsWith(".else")));
    }

    @Test
    void rejectsInvalidScheduleAndStepFields() {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("triggers", List.of(
                Map.of("key", "daily", "type", "schedule", "frequency", "weekly", "hourOfDay", 25)));
        spec.put("steps", List.of(
                Map.of("id", "Bad Id", "type", "mcp_tool", "toolRef", "not-a-ref", "retries", 9),
                Map.of("id", "s2", "type", "approval", "title", "", "requiredApprovals", 5),
                Map.of("id", "s3", "type", "wait", "seconds", 999)));
        Result result = validator.validate(spec, Map.of());
        assertFalse(result.valid());
        assertTrue(result.errors().size() >= 4);
    }

    @Test
    void rejectsTooManySteps() {
        java.util.ArrayList<Map<String, Object>> steps = new java.util.ArrayList<>();
        for (int index = 0; index < WorkflowSpecValidator.MAX_STEPS + 1; index += 1) {
            steps.add(Map.of("id", "s" + index, "type", "wait", "seconds", 1));
        }
        Result result = validator.validate(Map.of("steps", steps), Map.of());
        assertFalse(result.valid());
    }
}

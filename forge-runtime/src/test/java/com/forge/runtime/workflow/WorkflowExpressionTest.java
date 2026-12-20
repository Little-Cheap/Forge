package com.forge.runtime.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WorkflowExpressionTest {

    private final WorkflowExpression expression = new WorkflowExpression(new ObjectMapper());
    private final WorkflowConditionEvaluator conditions = new WorkflowConditionEvaluator(expression);

    private Map<String, Object> context() {
        Map<String, Object> steps = new LinkedHashMap<>();
        steps.put("s1", Map.of(
                "text", "hello",
                "data", Map.of("echo", "high", "count", 2),
                "list", List.of("a", "b")));
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("input", Map.of("message", "hello", "priority", "high", "count", 3));
        context.put("steps", steps);
        context.put("variables", Map.of("prefix", "wf"));
        return context;
    }

    @Test
    void rendersExactPlaceholderWithOriginalType() {
        assertEquals("hello", expression.render("{{input.message}}", context()));
        assertEquals(3, expression.render("{{input.count}}", context()));
        assertEquals("high", expression.render("{{steps.s1.data.echo}}", context()));
        assertNull(expression.render("{{steps.missing.text}}", context()));
    }

    @Test
    void rendersInlineAndNestedStructures() {
        assertEquals("wf: hello", expression.render("{{variables.prefix}}: {{input.message}}", context()));
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("msg", "{{input.message}}");
        template.put("count", "{{steps.s1.data.count}}");
        template.put("nested", List.of("{{steps.s1.data.echo}}", "literal"));
        Map<?, ?> rendered = (Map<?, ?>) expression.render(template, context());
        assertEquals("hello", rendered.get("msg"));
        assertEquals(2, rendered.get("count"));
        assertEquals(List.of("high", "literal"), rendered.get("nested"));
    }

    @Test
    void evaluatesConditionOperators() {
        assertTrue(conditions.evaluate("{{steps.s1.data.echo}} == \"high\"", context()));
        assertFalse(conditions.evaluate("{{steps.s1.data.echo}} != \"high\"", context()));
        assertTrue(conditions.evaluate("{{input.count}} >= 3 && {{steps.s1.data.echo}} == \"high\"",
                context()));
        assertTrue(conditions.evaluate("{{input.priority}} == \"low\" || {{input.count}} > 2", context()));
        assertTrue(conditions.evaluate("{{steps.s1.text}} contains \"ell\"", context()));
        assertTrue(conditions.evaluate("{{steps.s1.list}} contains \"b\"", context()));
        assertTrue(conditions.evaluate("{{steps.s1.text}} startsWith \"he\"", context()));
        assertTrue(conditions.evaluate("{{steps.s1.data.echo}} matches \"h.*\"", context()));
        assertFalse(conditions.evaluate("{{input.count}} < 2", context()));
        assertTrue(conditions.evaluate("{{steps.s1.text}} != null", context()));
        assertFalse(conditions.evaluate("{{steps.missing.text}} == \"x\"", context()));
    }

    @Test
    void supportsParenthesesAndNegation() {
        assertTrue(conditions.evaluate("!({{input.count}} < 2)", context()));
        assertTrue(conditions.evaluate("({{input.count}} == 3) && ({{input.priority}} == \"high\")",
                context()));
        assertFalse(conditions.evaluate("{{input.count}} == 3 && {{input.priority}} == \"low\"",
                context()));
    }
}

package com.forge.runtime.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * 模型侧工具循环的纯逻辑单测：多轮调用、审批结论回传、循环上限与非法参数保护。
 *
 * <p>工具执行与模型调用都通过桩实现，验证循环协议本身；策略/审批/凭据的真实联动见
 * {@link com.forge.runtime.tool.McpToolExecutorTest}。
 */
class AgentToolLoopTest {

    private final AgentToolLoop loop = new AgentToolLoop(new ObjectMapper());

    private static AgentToolLoop.ToolCall call(String id, String name, String arguments) {
        return new AgentToolLoop.ToolCall(id, name, arguments);
    }

    private static AgentToolLoop.ToolResult ok(String ref, String text) {
        return new AgentToolLoop.ToolResult(ref, true, "succeeded", text, null, null, null, 12);
    }

    private static AgentToolLoop.ToolResult failed(String ref, String code, String message) {
        return new AgentToolLoop.ToolResult(ref, false, "failed", "", code, message, null, 8);
    }

    @Test
    void executesMultipleRoundsUntilModelStopsRequestingTools() {
        List<List<AgentToolLoop.Message>> seen = new ArrayList<>();
        AtomicInteger toolInvocations = new AtomicInteger();

        AgentToolLoop.Result result = loop.run(
                new AgentToolLoop.Request("系统提示", "目标：查客户并发工单",
                        new AgentToolLoop.Limits(6, 8)),
                (round, messages) -> {
                    seen.add(messages);
                    if (round == 1) {
                        return new AgentToolLoop.Completion("", List.of(
                                call("call_1", "mcp.crm.find_customer", "{\"query\":\"张三\"}")),
                                10, 4, true);
                    }
                    return new AgentToolLoop.Completion("已根据工具结果完成答复", List.of(), 12, 6, true);
                },
                (index, toolCall) -> {
                    toolInvocations.incrementAndGet();
                    return ok(toolCall.name(), "找到客户 C-001");
                },
                new AgentToolLoop.Observer() {
                });

        assertEquals("已根据工具结果完成答复", result.text());
        assertEquals(2, result.rounds());
        assertEquals(1, result.toolCalls());
        assertEquals(1, toolInvocations.get());
        assertTrue(result.mock());
        // 第二轮模型上下文必须包含 assistant tool_calls 与 tool 结果，并带不可信标记。
        List<AgentToolLoop.Message> second = seen.get(1);
        assertEquals(4, second.size());
        assertEquals("assistant", second.get(2).role());
        assertEquals(1, second.get(2).toolCalls().size());
        assertEquals("tool", second.get(3).role());
        assertEquals("call_1", second.get(3).toolCallId());
        assertTrue(second.get(3).content().startsWith(AgentToolLoop.UNTRUSTED_PREFIX));
        assertTrue(second.get(3).content().contains("找到客户 C-001"));
    }

    @Test
    void feedsApprovalRejectionBackToModel() {
        List<AgentToolLoop.Message> finalMessages = new ArrayList<>();

        AgentToolLoop.Result result = loop.run(
                new AgentToolLoop.Request("系统提示", "目标：创建工单",
                        new AgentToolLoop.Limits(6, 8)),
                (round, messages) -> {
                    if (round == 1) {
                        return new AgentToolLoop.Completion("", List.of(
                                call("call_1", "mcp.crm.create_ticket", "{\"subject\":\"售后\"}")),
                                10, 4, true);
                    }
                    finalMessages.addAll(messages);
                    return new AgentToolLoop.Completion("审批被拒绝，已改为给出人工处理建议",
                            List.of(), 12, 8, true);
                },
                (index, toolCall) -> failed(toolCall.name(), "APPROVAL_REJECTED",
                        "人工审批未通过或已超时"),
                new AgentToolLoop.Observer() {
                });

        assertTrue(result.text().contains("审批被拒绝"));
        String toolMessage = finalMessages.get(finalMessages.size() - 1).content();
        assertTrue(toolMessage.startsWith(AgentToolLoop.UNTRUSTED_PREFIX));
        assertTrue(toolMessage.contains("APPROVAL_REJECTED"));
        assertTrue(toolMessage.contains("\"ok\":false"));
    }

    @Test
    void stopsWhenRoundLimitReached() {
        AgentToolLoop.LimitExceededException error = assertThrows(
                AgentToolLoop.LimitExceededException.class,
                () -> loop.run(new AgentToolLoop.Request("系统提示", "目标：死循环",
                                new AgentToolLoop.Limits(3, 20)),
                        (round, messages) -> new AgentToolLoop.Completion("",
                                List.of(call("call_" + round, "mcp.crm.echo", "{}")), 5, 2, true),
                        (index, toolCall) -> ok(toolCall.name(), "回显"),
                        new AgentToolLoop.Observer() {
                        }));
        assertEquals("RUN_TURN_LIMIT_EXCEEDED", error.code());
    }

    @Test
    void stopsWhenToolCallLimitReached() {
        AgentToolLoop.LimitExceededException error = assertThrows(
                AgentToolLoop.LimitExceededException.class,
                () -> loop.run(new AgentToolLoop.Request("系统提示", "目标：批量调用",
                                new AgentToolLoop.Limits(6, 3)),
                        (round, messages) -> new AgentToolLoop.Completion("", List.of(
                                call("a" + round, "mcp.crm.echo", "{}"),
                                call("b" + round, "mcp.crm.echo", "{}")), 5, 2, true),
                        (index, toolCall) -> ok(toolCall.name(), "回显"),
                        new AgentToolLoop.Observer() {
                        }));
        assertEquals("RUN_TOOL_CALL_LIMIT_EXCEEDED", error.code());
    }

    @Test
    void terminatesAfterTwoConsecutiveInvalidArguments() {
        AgentToolLoop.LimitExceededException error = assertThrows(
                AgentToolLoop.LimitExceededException.class,
                () -> loop.run(new AgentToolLoop.Request("系统提示", "目标：非法参数",
                                new AgentToolLoop.Limits(6, 8)),
                        (round, messages) -> new AgentToolLoop.Completion("",
                                List.of(call("call_" + round, "mcp.crm.echo", "不是JSON")),
                                5, 2, true),
                        (index, toolCall) -> failed(toolCall.name(), "TOOL_ARGS_INVALID",
                                "参数不符合工具 inputSchema"),
                        new AgentToolLoop.Observer() {
                        }));
        assertEquals("RUN_TOOL_ARGS_INVALID", error.code());
    }

    @Test
    void keepsToolErrorsStructuredAndUntrusted() {
        List<AgentToolLoop.Message> finalMessages = new ArrayList<>();
        loop.run(new AgentToolLoop.Request("系统提示", "目标：工具失败",
                        new AgentToolLoop.Limits(6, 8)),
                (round, messages) -> {
                    if (round == 1) {
                        return new AgentToolLoop.Completion("",
                                List.of(call("call_1", "mcp.crm.echo", "{}")), 5, 2, true);
                    }
                    finalMessages.addAll(messages);
                    return new AgentToolLoop.Completion("工具暂时不可用，请稍后重试", List.of(),
                            5, 3, true);
                },
                (index, toolCall) -> failed(toolCall.name(), "UPSTREAM_TIMEOUT", "CRM 服务超时"),
                new AgentToolLoop.Observer() {
                });

        String toolMessage = finalMessages.get(finalMessages.size() - 1).content();
        assertFalse(toolMessage.contains("Exception"));
        assertTrue(toolMessage.contains("UPSTREAM_TIMEOUT"));
        assertTrue(toolMessage.contains("CRM 服务超时"));
    }

    @Test
    void returnsPlainAnswerWhenModelNeverCallsTools() {
        AgentToolLoop.Result result = loop.run(
                new AgentToolLoop.Request("系统提示", "目标：闲聊", new AgentToolLoop.Limits(3, 3)),
                (round, messages) -> new AgentToolLoop.Completion("直接回答", List.of(), 3, 2, false),
                (index, toolCall) -> {
                    throw new AssertionError("不应执行工具");
                },
                new AgentToolLoop.Observer() {
                });
        assertEquals("直接回答", result.text());
        assertEquals(0, result.toolCalls());
        assertEquals(1, result.rounds());
    }

    @Test
    void toolSpecsCarryJsonSchema() {
        AgentToolLoop.ToolSpec spec = new AgentToolLoop.ToolSpec("mcp.crm.echo", "回显",
                Map.of("type", "object"));
        assertEquals("mcp.crm.echo", spec.name());
        assertEquals("object", spec.parameters().get("type"));
    }
}

package com.forge.api.agent;

import com.forge.common.error.ForgeException;
import com.forge.contracts.agent.AgentTemplateView;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 内置 Agent 模板。P4 的「自动创建」只允许按这些固定模板批量复制，
 * 不做无约束自主生成，避免把不可审计的提示词直接带进运行。
 */
@Component
public class AgentTemplates {

    private static final List<AgentTemplateView> TEMPLATES = List.of(
            new AgentTemplateView(
                    "general_assistant",
                    "通用助手",
                    "基于知识库回答业务问题，输出带引用",
                    "assistant",
                    "forge-standard",
                    "你是企业知识助手。只依据提供的知识片段回答；没有依据时明确说明无法确认，不要编造。",
                    List.of("builtin:knowledge_search"),
                    List.of(),
                    "资料检索与初稿撰写"),
            new AgentTemplateView(
                    "task_coordinator",
                    "任务协调者",
                    "负责拆解目标、分派子任务并汇总团队结果",
                    "coordinator",
                    "forge-standard",
                    "你是团队协调者。先拆解目标为可执行子任务，再根据成员产出汇总；指出未完成项与风险，不虚构成员结果。",
                    List.of("builtin:knowledge_search"),
                    List.of(),
                    "协调者"),
            new AgentTemplateView(
                    "research_analyst",
                    "资料分析员",
                    "检索制度与资料，输出结构化要点",
                    "analyst",
                    "forge-standard",
                    "你是资料分析员。围绕子任务检索并整理事实，按要点输出，标注引用的知识库片段；缺少证据时说明缺口。",
                    List.of("builtin:knowledge_search", "mcp:crm.find_customer"),
                    List.of(),
                    "资料检索与校验"),
            new AgentTemplateView(
                    "report_writer",
                    "报告撰写员",
                    "把分析结论组织成可交付文档",
                    "writer",
                    "forge-standard",
                    "你是报告撰写员。把输入的分析结论组织成结构清晰的报告，保留关键数据与引用，不添加没有来源的结论。",
                    List.of("builtin:knowledge_search"),
                    List.of(),
                    "报告与文档生成"),
            new AgentTemplateView(
                    "quality_reviewer",
                    "质量审校员",
                    "检查事实一致性、引用完整性与表达风险",
                    "reviewer",
                    "forge-standard",
                    "你是质量审校员。检查输入中的事实一致性、引用完整性与合规风险，输出问题清单与修订建议。",
                    List.of("builtin:knowledge_search"),
                    List.of(),
                    "质量审校"));

    private static final Map<String, AgentTemplateView> BY_KEY = TEMPLATES.stream()
            .collect(Collectors.toUnmodifiableMap(AgentTemplateView::key, Function.identity()));

    public List<AgentTemplateView> list() {
        return TEMPLATES;
    }

    public AgentTemplateView require(String key) {
        AgentTemplateView template = key == null ? null : BY_KEY.get(key);
        if (template == null) {
            throw ForgeException.badRequest("AGENT_TEMPLATE_NOT_FOUND", "未知 Agent 模板：" + key);
        }
        return template;
    }
}

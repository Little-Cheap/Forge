package com.forge.runtime.report;

import java.util.List;

/**
 * 内置报表模板。模板是代码资产：列、口径与 SQL 同源，避免租户自定义口径导致同名指标不一致。
 * 租户可配置的是时间/筛选参数与定时任务，不能新增模板或改写 SQL。
 */
public enum ReportTemplate {

    QUALITY_OVERVIEW("quality_overview", "质量概览",
            "会话、消息、兜底、好评、工单与 SLA 的核心指标汇总，适合日报/周报推送。",
            List.of(
                    new ReportColumn("metric", "指标", ColumnType.STRING),
                    new ReportColumn("value", "数值", ColumnType.NUMBER),
                    new ReportColumn("unit", "单位", ColumnType.STRING),
                    new ReportColumn("definition", "口径", ColumnType.STRING))),

    SESSION_DAILY("session_daily", "会话与消息日趋势",
            "按租户时区自然日汇总会话量、消息量、兜底率与好评率。",
            List.of(
                    new ReportColumn("date", "日期", ColumnType.DATE),
                    new ReportColumn("sessions", "会话量", ColumnType.NUMBER),
                    new ReportColumn("messages", "消息量", ColumnType.NUMBER),
                    new ReportColumn("fallbackAnswers", "兜底答案", ColumnType.NUMBER),
                    new ReportColumn("fallbackRate", "兜底率", ColumnType.PERCENT),
                    new ReportColumn("positive", "好评", ColumnType.NUMBER),
                    new ReportColumn("negative", "差评", ColumnType.NUMBER),
                    new ReportColumn("positiveRate", "好评率", ColumnType.PERCENT))),

    TICKET_DETAIL("ticket_detail", "工单明细",
            "按创建时间筛选工单，含状态、来源、优先级、首次响应与解决 SLA 结果。",
            List.of(
                    new ReportColumn("ticketNo", "工单号", ColumnType.STRING),
                    new ReportColumn("title", "标题", ColumnType.STRING),
                    new ReportColumn("type", "类型", ColumnType.STRING),
                    new ReportColumn("priority", "优先级", ColumnType.STRING),
                    new ReportColumn("status", "状态", ColumnType.STRING),
                    new ReportColumn("source", "来源", ColumnType.STRING),
                    new ReportColumn("requesterName", "提交人", ColumnType.STRING),
                    new ReportColumn("assigneeName", "处理人", ColumnType.STRING),
                    new ReportColumn("createdAt", "创建时间", ColumnType.DATETIME),
                    new ReportColumn("firstRespondedAt", "首次响应", ColumnType.DATETIME),
                    new ReportColumn("resolvedAt", "解决时间", ColumnType.DATETIME),
                    new ReportColumn("resolveSlaMet", "解决 SLA 达标", ColumnType.BOOLEAN))),

    TICKET_BREAKDOWN("ticket_breakdown", "工单分布",
            "按状态、来源、优先级三个维度统计工单量，同一次查询内完成。",
            List.of(
                    new ReportColumn("dimension", "维度", ColumnType.STRING),
                    new ReportColumn("key", "取值", ColumnType.STRING),
                    new ReportColumn("count", "工单量", ColumnType.NUMBER))),

    TICKET_SLA("ticket_sla", "工单 SLA 分析",
            "按优先级统计首次响应与解决时长中位数、SLA 达成率。",
            List.of(
                    new ReportColumn("priority", "优先级", ColumnType.STRING),
                    new ReportColumn("total", "工单量", ColumnType.NUMBER),
                    new ReportColumn("resolved", "已解决", ColumnType.NUMBER),
                    new ReportColumn("firstResponseP50Minutes", "首次响应中位数(分)", ColumnType.NUMBER),
                    new ReportColumn("resolutionP50Minutes", "解决时长中位数(分)", ColumnType.NUMBER),
                    new ReportColumn("firstResponseSlaRate", "首次响应达标率", ColumnType.PERCENT),
                    new ReportColumn("resolveSlaRate", "解决达标率", ColumnType.PERCENT))),

    CHANNEL_SUMMARY("channel_summary", "渠道分布",
            "按 Web / 飞书拆分会话、消息、兜底、反馈与工单量。",
            List.of(
                    new ReportColumn("channel", "渠道", ColumnType.STRING),
                    new ReportColumn("sessions", "会话量", ColumnType.NUMBER),
                    new ReportColumn("messages", "消息量", ColumnType.NUMBER),
                    new ReportColumn("fallbackAnswers", "兜底答案", ColumnType.NUMBER),
                    new ReportColumn("fallbackRate", "兜底率", ColumnType.PERCENT),
                    new ReportColumn("positive", "好评", ColumnType.NUMBER),
                    new ReportColumn("negative", "差评", ColumnType.NUMBER),
                    new ReportColumn("positiveRate", "好评率", ColumnType.PERCENT),
                    new ReportColumn("tickets", "工单量", ColumnType.NUMBER))),

    NEGATIVE_FEEDBACK("negative_feedback", "差评明细",
            "导出负反馈及原因标签，用于主管归因与知识补充；不含会话正文。",
            List.of(
                    new ReportColumn("messageId", "消息 ID", ColumnType.STRING),
                    new ReportColumn("sessionId", "会话 ID", ColumnType.STRING),
                    new ReportColumn("reason", "原因", ColumnType.STRING),
                    new ReportColumn("comment", "补充说明", ColumnType.STRING),
                    new ReportColumn("channel", "渠道", ColumnType.STRING),
                    new ReportColumn("createdAt", "反馈时间", ColumnType.DATETIME)));

    private final String key;
    private final String displayName;
    private final String description;
    private final List<ReportColumn> columns;

    ReportTemplate(String key, String displayName, String description, List<ReportColumn> columns) {
        this.key = key;
        this.displayName = displayName;
        this.description = description;
        this.columns = columns;
    }

    public String key() {
        return key;
    }

    public String displayName() {
        return displayName;
    }

    public String description() {
        return description;
    }

    public List<ReportColumn> columns() {
        return columns;
    }

    public static ReportTemplate fromKey(String key) {
        if (key != null) {
            for (ReportTemplate template : values()) {
                if (template.key.equals(key)) {
                    return template;
                }
            }
        }
        return null;
    }

    public enum ColumnType {
        STRING,
        NUMBER,
        PERCENT,
        DATE,
        DATETIME,
        BOOLEAN
    }

    public record ReportColumn(String key, String title, ColumnType type) {
    }
}

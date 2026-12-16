package com.forge.runtime.report;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 飞书摘要文本：只使用报表查询结果中的数字，不调用模型、不做估算。
 * 完整数据留在控制台按权限查看，渠道只推送摘要与入口。
 */
public final class ReportSummaryBuilder {

    private ReportSummaryBuilder() {
    }

    public static String build(String title, ReportResult result, String consoleBaseUrl) {
        StringBuilder text = new StringBuilder(title).append('\n');
        text.append("统计区间：").append(result.range().from()).append(" ~ ")
                .append(result.range().to()).append("（").append(result.range().timezone()).append("）")
                .append('\n');
        if (result.columns().isEmpty()) {
            text.append("数据行数：0\n");
        } else if ("quality_overview".equals(result.templateKey())) {
            result.rows().stream().limit(10).forEach(row -> text.append(value(row.get("metric")))
                    .append("：").append(value(row.get("value")))
                    .append(value(row.get("unit"))).append('\n'));
        } else {
            text.append("数据行数：").append(result.total()).append('\n');
            result.rows().stream().limit(5).forEach(row -> {
                StringBuilder line = new StringBuilder();
                for (ReportTemplate.ReportColumn column : result.columns()) {
                    if (!line.isEmpty()) {
                        line.append(" | ");
                    }
                    line.append(column.title()).append('=')
                            .append(value(row.get(column.key()), column.type()));
                }
                text.append(line).append('\n');
            });
            if (result.total() > 5) {
                text.append("……仅展示前 5 行\n");
            }
        }
        String link = consoleBaseUrl == null || consoleBaseUrl.isBlank()
                ? "/analytics/reports" : consoleBaseUrl.replaceAll("/$", "") + "/analytics/reports";
        text.append("完整数据：").append(link);
        String rendered = text.toString();
        return rendered.length() <= 1200 ? rendered : rendered.substring(0, 1200) + "…";
    }

    private static String value(Object raw, ReportTemplate.ColumnType type) {
        String rendered = value(raw);
        if (type == ReportTemplate.ColumnType.PERCENT && raw != null) {
            return rendered + "%";
        }
        if (type == ReportTemplate.ColumnType.BOOLEAN) {
            return Boolean.TRUE.equals(raw) ? "是" : "否";
        }
        return rendered;
    }

    private static String value(Object raw) {
        if (raw == null) {
            return "—";
        }
        if (raw instanceof Number number) {
            return new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
        }
        if (raw instanceof Boolean bool) {
            return bool ? "是" : "否";
        }
        if (raw instanceof List<?>) {
            return "—";
        }
        if (raw instanceof Map<?, ?>) {
            return "—";
        }
        return String.valueOf(raw);
    }
}

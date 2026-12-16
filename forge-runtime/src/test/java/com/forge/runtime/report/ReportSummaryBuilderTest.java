package com.forge.runtime.report;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.forge.runtime.report.ReportTemplate.ReportColumn;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReportSummaryBuilderTest {

    @Test
    void overviewSummaryUsesOnlyQueryValues() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("metric", "会话量");
        row.put("value", 12L);
        row.put("unit", "次");
        row.put("definition", "时间范围内创建的会话数");
        ReportResult result = new ReportResult("quality_overview", "质量概览",
                new ReportResult.Range("2026-12-09", "2026-12-15", "Asia/Shanghai"),
                List.of(new ReportColumn("metric", "指标", ReportTemplate.ColumnType.STRING),
                        new ReportColumn("value", "数值", ReportTemplate.ColumnType.NUMBER),
                        new ReportColumn("unit", "单位", ReportTemplate.ColumnType.STRING)),
                List.of(row), 1, 1, 20, "now");

        String summary = ReportSummaryBuilder.build("【Forge 报表】日报", result, "http://console:5173");

        assertTrue(summary.contains("会话量：12次"));
        assertTrue(summary.contains("2026-12-09 ~ 2026-12-15"));
        assertTrue(summary.contains("http://console:5173/analytics/reports"));
        assertFalse(summary.contains("null"));
    }

    @Test
    void genericSummaryShowsRowCountAndPercentSuffix() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("date", "2026-12-15");
        row.put("fallbackRate", 16.67);
        ReportResult result = new ReportResult("session_daily", "会话与消息日趋势",
                new ReportResult.Range("2026-12-15", "2026-12-15", "Asia/Shanghai"),
                List.of(new ReportColumn("date", "日期", ReportTemplate.ColumnType.DATE),
                        new ReportColumn("fallbackRate", "兜底率", ReportTemplate.ColumnType.PERCENT)),
                List.of(row), 3, 1, 20, "now");

        String summary = ReportSummaryBuilder.build("【Forge 报表】日报", result, null);

        assertTrue(summary.contains("数据行数：3"));
        assertTrue(summary.contains("兜底率=16.67%"));
    }
}

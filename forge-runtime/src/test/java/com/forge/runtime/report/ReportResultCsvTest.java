package com.forge.runtime.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.forge.runtime.report.ReportTemplate.ReportColumn;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReportResultCsvTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void csvHasBomPercentAndEscaping() {
        ReportColumn channel = new ReportColumn("channel", "渠道", ReportTemplate.ColumnType.STRING);
        ReportColumn rate = new ReportColumn("rate", "兜底率", ReportTemplate.ColumnType.PERCENT);
        ReportColumn time = new ReportColumn("createdAt", "时间", ReportTemplate.ColumnType.DATETIME);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("channel", "Web,移动端");
        row.put("rate", 16.666);
        row.put("createdAt", OffsetDateTime.parse("2026-12-15T16:00:00Z"));
        ReportResult result = new ReportResult("session_daily", "会话与消息日趋势",
                new ReportResult.Range("2026-12-01", "2026-12-15", "Asia/Shanghai"),
                List.of(channel, rate, time), List.of(row), 1, 1, 20, "2026-12-16T00:00:00Z");

        String csv = result.toCsv(SHANGHAI);

        assertTrue(csv.startsWith("\uFEFF"));
        assertTrue(csv.contains("渠道,兜底率,时间"));
        assertTrue(csv.contains("\"Web,移动端\",16.666%,"));
        assertTrue(csv.contains("2026-12-16 00:00:00"));
        assertEquals(2, csv.lines().count());
    }

    @Test
    void nullBecomesEmptyCellAndBooleanUsesChinese() {
        ReportColumn flag = new ReportColumn("ok", "达标", ReportTemplate.ColumnType.BOOLEAN);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("ok", true);
        ReportResult result = new ReportResult("ticket_detail", "工单明细",
                new ReportResult.Range("2026-12-01", "2026-12-01", "Asia/Shanghai"),
                List.of(new ReportColumn("title", "标题", ReportTemplate.ColumnType.STRING), flag),
                List.of(row), 1, 1, 20, "now");

        String csv = result.toCsv(SHANGHAI);

        assertTrue(csv.contains(",是"));
    }
}

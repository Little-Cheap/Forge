package com.forge.runtime.report;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/** 一次报表查询结果。分页信息与列定义一并返回，前端不硬编码列。 */
public record ReportResult(String templateKey, String templateName, Range range,
                           List<ReportTemplate.ReportColumn> columns, List<Map<String, Object>> rows,
                           long total, int page, int pageSize, String generatedAt) {

    public ReportResult {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }

    public String toCsv(ZoneId zone) {
        StringBuilder csv = new StringBuilder("\uFEFF");
        csv.append(join(columns.stream().map(ReportTemplate.ReportColumn::title).toList())).append('\n');
        DateTimeFormatter datetime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        for (Map<String, Object> row : rows) {
            List<String> values = columns.stream()
                    .map(column -> format(row.get(column.key()), column.type(), zone, datetime))
                    .toList();
            csv.append(join(values)).append('\n');
        }
        return csv.toString();
    }

    private static String format(Object value, ReportTemplate.ColumnType type, ZoneId zone,
                                 DateTimeFormatter datetime) {
        if (value == null) {
            return "";
        }
        return switch (type) {
            case PERCENT -> stripTrailingZeros(value) + "%";
            case DATETIME -> value instanceof OffsetDateTime offset
                    ? offset.atZoneSameInstant(zone).format(datetime)
                    : String.valueOf(value);
            case DATE, STRING -> String.valueOf(value);
            case BOOLEAN -> Boolean.TRUE.equals(value) ? "是" : "否";
            case NUMBER -> stripTrailingZeros(value);
        };
    }

    private static String stripTrailingZeros(Object value) {
        if (value instanceof Number number) {
            return new java.math.BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
        }
        return String.valueOf(value);
    }

    private static String join(List<String> values) {
        return values.stream().map(ReportResult::escape).collect(java.util.stream.Collectors.joining(","));
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    public record Range(String from, String to, String timezone) {
    }
}

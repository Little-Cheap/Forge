package com.forge.runtime.report;

import java.util.Map;

/** 报表参数（时间范围与筛选）。所有筛选在 SQL 层生效，不使用内存过滤。 */
public record ReportFilter(String from, String to, String channel, String status, String priority,
                           String source, String type) {

    public static ReportFilter of(String from, String to, String channel, String status,
                                  String priority, String source, String type) {
        return new ReportFilter(blankToNull(from), blankToNull(to), blankToNull(channel),
                blankToNull(status), blankToNull(priority), blankToNull(source), blankToNull(type));
    }

    public Map<String, String> toMap() {
        java.util.LinkedHashMap<String, String> values = new java.util.LinkedHashMap<>();
        put(values, "from", from);
        put(values, "to", to);
        put(values, "channel", channel);
        put(values, "status", status);
        put(values, "priority", priority);
        put(values, "source", source);
        put(values, "type", type);
        return values;
    }

    private static void put(Map<String, String> target, String key, String value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}

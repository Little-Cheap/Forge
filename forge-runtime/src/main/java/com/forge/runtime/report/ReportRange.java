package com.forge.runtime.report;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;

/**
 * 报表/看板时间范围：入参是租户时区下的自然日（含首尾），
 * 查询时转换成 UTC 的 [start, end+1day) 半开区间，避免跨时区重复或漏算。
 */
public record ReportRange(LocalDate from, LocalDate to, ZoneId zone) {

    public static ReportRange parse(String from, String to, ZoneId defaultZone, int defaultDays,
                                    int maxDays) {
        LocalDate today = LocalDate.now(defaultZone);
        LocalDate parsedTo = parseDate(to, today);
        LocalDate parsedFrom = parseDate(from, parsedTo.minusDays(Math.max(defaultDays, 1) - 1L));
        if (parsedFrom.isAfter(parsedTo)) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "开始日期不能晚于结束日期");
        }
        if (parsedFrom.plusDays(maxDays).isBefore(parsedTo)) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "时间范围不能超过 " + maxDays + " 天");
        }
        return new ReportRange(parsedFrom, parsedTo, defaultZone);
    }

    public Instant startInstant() {
        return from.atStartOfDay(zone).toInstant();
    }

    /** 结束日的次日 00:00（UTC 瞬时），SQL 使用 created_at < endExclusive。 */
    public Instant endExclusiveInstant() {
        return to.plusDays(1).atStartOfDay(zone).toInstant();
    }

    public ZonedDateTime startZoned() {
        return from.atStartOfDay(zone);
    }

    public ZonedDateTime endZoned() {
        return to.plusDays(1).atStartOfDay(zone);
    }

    public String zoneId() {
        return zone.getId();
    }

    private static LocalDate parseDate(String value, LocalDate fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeParseException ex) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "日期格式必须是 YYYY-MM-DD：" + value);
        }
    }
}

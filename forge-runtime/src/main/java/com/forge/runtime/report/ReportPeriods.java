package com.forge.runtime.report;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * 定时报表的时间计算（纯函数，便于单测）：
 * 日报统计「昨天」，周报统计「过去 7 天（不含今天）」，均在租户时区下计算。
 */
public final class ReportPeriods {

    private ReportPeriods() {
    }

    public static Instant nextRun(String frequency, Integer dayOfWeek, int hourOfDay, String timezone,
                                  Instant now) {
        ZoneId zone = ZoneId.of(timezone);
        ZonedDateTime current = now.atZone(zone);
        LocalTime runAt = LocalTime.of(hourOfDay, 0);
        LocalDate candidate;
        if ("weekly".equals(frequency)) {
            int target = dayOfWeek == null ? DayOfWeek.MONDAY.getValue() : dayOfWeek;
            int today = current.getDayOfWeek().getValue();
            int delta = Math.floorMod(target - today, 7);
            candidate = current.toLocalDate().plusDays(delta);
            if (delta == 0 && !current.toLocalTime().isBefore(runAt)) {
                candidate = candidate.plusWeeks(1);
            }
        } else {
            candidate = current.toLocalDate();
            if (!current.toLocalTime().isBefore(runAt)) {
                candidate = candidate.plusDays(1);
            }
        }
        return candidate.atTime(runAt).atZone(zone).toInstant();
    }

    /** 报表统计范围：日报=昨天；周报=过去 7 天（含昨天，不含今天）。 */
    public static ReportRange periodRange(String frequency, String timezone, Instant now) {
        ZoneId zone = ZoneId.of(timezone);
        LocalDate today = now.atZone(zone).toLocalDate();
        LocalDate to = today.minusDays(1);
        LocalDate from = "weekly".equals(frequency) ? today.minusDays(7) : to;
        return new ReportRange(from, to, zone);
    }
}

package com.forge.runtime.report;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class ReportPeriodsTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void dailyBeforeRunHourRunsToday() {
        Instant now = ZonedDateTime.of(LocalDateTime.of(2026, 12, 16, 8, 0), SHANGHAI).toInstant();

        Instant next = ReportPeriods.nextRun("daily", null, 9, "Asia/Shanghai", now);

        assertEquals(ZonedDateTime.of(LocalDateTime.of(2026, 12, 16, 9, 0), SHANGHAI).toInstant(), next);
    }

    @Test
    void dailyAfterRunHourRunsTomorrow() {
        Instant now = ZonedDateTime.of(LocalDateTime.of(2026, 12, 16, 9, 0), SHANGHAI).toInstant();

        Instant next = ReportPeriods.nextRun("daily", null, 9, "Asia/Shanghai", now);

        assertEquals(ZonedDateTime.of(LocalDateTime.of(2026, 12, 17, 9, 0), SHANGHAI).toInstant(), next);
    }

    @Test
    void weeklyMovesToNextWeekAfterTodaysSlot() {
        // 2026-12-16 是周三；周三 09:00 的周报，在 10:00 计算应落到下周三。
        Instant now = ZonedDateTime.of(LocalDateTime.of(2026, 12, 16, 10, 0), SHANGHAI).toInstant();

        Instant next = ReportPeriods.nextRun("weekly", 3, 9, "Asia/Shanghai", now);

        assertEquals(ZonedDateTime.of(LocalDateTime.of(2026, 12, 23, 9, 0), SHANGHAI).toInstant(), next);
    }

    @Test
    void dailyPeriodCoversYesterday() {
        Instant now = ZonedDateTime.of(LocalDateTime.of(2026, 12, 16, 9, 0), SHANGHAI).toInstant();

        ReportRange range = ReportPeriods.periodRange("daily", "Asia/Shanghai", now);

        assertEquals(LocalDate.of(2026, 12, 15), range.from());
        assertEquals(LocalDate.of(2026, 12, 15), range.to());
    }

    @Test
    void weeklyPeriodCoversPreviousSevenDays() {
        Instant now = ZonedDateTime.of(LocalDateTime.of(2026, 12, 16, 9, 0), SHANGHAI).toInstant();

        ReportRange range = ReportPeriods.periodRange("weekly", "Asia/Shanghai", now);

        assertEquals(LocalDate.of(2026, 12, 9), range.from());
        assertEquals(LocalDate.of(2026, 12, 15), range.to());
    }
}

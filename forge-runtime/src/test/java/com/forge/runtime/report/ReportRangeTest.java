package com.forge.runtime.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.forge.common.error.ForgeException;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class ReportRangeTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void defaultsToLastSevenDaysIncludingToday() {
        ReportRange range = ReportRange.parse(null, null, SHANGHAI, 7, 366);

        assertEquals(LocalDate.now(SHANGHAI), range.to());
        assertEquals(range.to().minusDays(6), range.from());
    }

    @Test
    void endIsExclusiveNextDayStart() {
        ReportRange range = ReportRange.parse("2026-12-01", "2026-12-07", SHANGHAI, 7, 366);

        assertEquals(7, java.time.Duration.between(range.startInstant(),
                range.endExclusiveInstant()).toDays());
        assertEquals("2026-12-08T00:00+08:00", range.endExclusiveInstant()
                .atZone(SHANGHAI).toOffsetDateTime().toString());
    }

    @Test
    void rejectsReversedRange() {
        assertThrows(ForgeException.class,
                () -> ReportRange.parse("2026-12-08", "2026-12-01", SHANGHAI, 7, 366));
    }

    @Test
    void rejectsRangeLongerThanLimit() {
        assertThrows(ForgeException.class,
                () -> ReportRange.parse("2025-01-01", "2026-12-01", SHANGHAI, 7, 366));
    }

    @Test
    void rejectsMalformedDate() {
        assertThrows(ForgeException.class,
                () -> ReportRange.parse("2026/12/01", "2026-12-02", SHANGHAI, 7, 366));
    }
}

package com.forge.api.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WorkflowSchedulesTest {

    @Test
    void dailyNextRunUsesTenantTimezone() {
        // 2026-12-20 01:00 UTC = 09:00 Asia/Shanghai，当天 09:00 已到点，应排到次日。
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 20, 1, 0, 0, 0, ZoneOffset.UTC);
        OffsetDateTime next = WorkflowSchedules.nextRun(Map.of(
                "frequency", "daily", "hourOfDay", 9, "timezone", "Asia/Shanghai"), now);
        assertEquals(OffsetDateTime.of(2026, 12, 21, 1, 0, 0, 0, ZoneOffset.UTC), next);

        OffsetDateTime earlier = OffsetDateTime.of(2026, 12, 20, 0, 30, 0, 0, ZoneOffset.UTC);
        OffsetDateTime sameDay = WorkflowSchedules.nextRun(Map.of(
                "frequency", "daily", "hourOfDay", 9, "timezone", "Asia/Shanghai"), earlier);
        assertEquals(OffsetDateTime.of(2026, 12, 20, 1, 0, 0, 0, ZoneOffset.UTC), sameDay);
    }

    @Test
    void weeklyNextRunSkipsToTargetDay() {
        // 2026-12-20 是周日；目标周一 09:00 上海时间 = 周一 01:00 UTC。
        OffsetDateTime sunday = OffsetDateTime.of(2026, 12, 20, 3, 0, 0, 0, ZoneOffset.UTC);
        OffsetDateTime next = WorkflowSchedules.nextRun(Map.of(
                "frequency", "weekly", "hourOfDay", 9, "dayOfWeek", 1,
                "timezone", "Asia/Shanghai"), sunday);
        assertEquals(OffsetDateTime.of(2026, 12, 21, 1, 0, 0, 0, ZoneOffset.UTC), next);
        assertTrue(next.isAfter(sunday));
    }
}

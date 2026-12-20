package com.forge.api.workflow;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Map;

/** 工作流定时触发器时间计算：与报表调度器一致，按租户时区的 daily/weekly 整点触发。 */
public final class WorkflowSchedules {

    private WorkflowSchedules() {
    }

    public static OffsetDateTime nextRun(Map<String, Object> config, OffsetDateTime now) {
        ZoneId zone = ZoneId.of(String.valueOf(config.getOrDefault("timezone", "Asia/Shanghai")));
        int hour = WorkflowSpecValidator.intValue(config.get("hourOfDay")) == null ? 9
                : WorkflowSpecValidator.intValue(config.get("hourOfDay"));
        String frequency = String.valueOf(config.getOrDefault("frequency", "daily"));
        ZonedDateTime localNow = now.atZoneSameInstant(zone);
        LocalTime time = LocalTime.of(Math.max(0, Math.min(23, hour)), 0);

        if ("weekly".equals(frequency)) {
            int dow = WorkflowSpecValidator.intValue(config.get("dayOfWeek")) == null ? 1
                    : WorkflowSpecValidator.intValue(config.get("dayOfWeek"));
            DayOfWeek target = DayOfWeek.of(Math.max(1, Math.min(7, dow)));
            LocalDate date = localNow.toLocalDate();
            ZonedDateTime candidate = ZonedDateTime.of(date, time, zone);
            while (candidate.getDayOfWeek() != target || !candidate.isAfter(localNow)) {
                candidate = candidate.plusDays(1);
            }
            return candidate.toOffsetDateTime().withOffsetSameInstant(ZoneOffset.UTC);
        }

        ZonedDateTime candidate = ZonedDateTime.of(localNow.toLocalDate(), time, zone);
        if (!candidate.isAfter(localNow)) {
            candidate = candidate.plusDays(1);
        }
        return candidate.toOffsetDateTime().withOffsetSameInstant(ZoneOffset.UTC);
    }
}

package com.forge.runtime.ticket;

/** 工单工作台指标，全部来自当前租户真实数据；无数据时返回 0 而不是占位值。 */
public record TicketStats(
        long pending,
        long overdue,
        long resolvedToday,
        Long avgFirstResponseMinutes,
        long total) {
}

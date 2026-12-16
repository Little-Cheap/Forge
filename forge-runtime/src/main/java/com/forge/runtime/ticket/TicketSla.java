package com.forge.runtime.ticket;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * P1 工单 SLA 口径（与产品详设的工单工作台一致）：
 * 首次响应 P0 30 分钟 / P1 2 小时 / P2 8 小时 / P3 24 小时；
 * 解决时限 P0 4 小时 / P1 8 小时 / P2 24 小时 / P3 72 小时。
 * 时限从创建时间起算；暂停/恢复计时在审批接入后补齐。
 */
public final class TicketSla {

    private TicketSla() {
    }

    public static Policy of(String priority) {
        return switch (priority == null ? "P2" : priority) {
            case "P0" -> new Policy(Duration.ofMinutes(30), Duration.ofHours(4));
            case "P1" -> new Policy(Duration.ofHours(2), Duration.ofHours(8));
            case "P3" -> new Policy(Duration.ofHours(24), Duration.ofHours(72));
            default -> new Policy(Duration.ofHours(8), Duration.ofHours(24));
        };
    }

    public static Instant firstResponseDue(Instant createdAt, String priority) {
        return createdAt.plus(of(priority).firstResponse());
    }

    public static Instant resolveDue(Instant createdAt, String priority) {
        return createdAt.plus(of(priority).resolve());
    }

    /** 剩余秒数，负数表示已超时。 */
    public static long remainingSeconds(OffsetDateTime dueAt, Instant now) {
        if (dueAt == null) {
            return 0;
        }
        return dueAt.toInstant().getEpochSecond() - now.getEpochSecond();
    }

    public static OffsetDateTime toOffset(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    public record Policy(Duration firstResponse, Duration resolve) {
    }
}

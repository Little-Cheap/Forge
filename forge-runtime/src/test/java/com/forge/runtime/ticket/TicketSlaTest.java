package com.forge.runtime.ticket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class TicketSlaTest {

    @Test
    void p0_has_thirty_minute_first_response_and_four_hour_resolve() {
        Instant createdAt = Instant.parse("2026-12-16T00:00:00Z");
        assertEquals(Instant.parse("2026-12-16T00:30:00Z"),
                TicketSla.firstResponseDue(createdAt, "P0"));
        assertEquals(Instant.parse("2026-12-16T04:00:00Z"),
                TicketSla.resolveDue(createdAt, "P0"));
    }

    @Test
    void p3_has_twenty_four_hour_first_response_and_seventy_two_hour_resolve() {
        Instant createdAt = Instant.parse("2026-12-16T00:00:00Z");
        assertEquals(Instant.parse("2026-12-17T00:00:00Z"),
                TicketSla.firstResponseDue(createdAt, "P3"));
        assertEquals(Instant.parse("2026-12-19T00:00:00Z"),
                TicketSla.resolveDue(createdAt, "P3"));
    }

    @Test
    void remaining_seconds_are_negative_when_overdue() {
        OffsetDateTime due = OffsetDateTime.of(2026, 12, 16, 1, 0, 0, 0, ZoneOffset.UTC);
        Instant now = Instant.parse("2026-12-16T01:30:00Z");
        assertEquals(-1800, TicketSla.remainingSeconds(due, now));
        assertEquals(1800, TicketSla.remainingSeconds(due, Instant.parse("2026-12-16T00:30:00Z")));
    }

    @Test
    void policy_is_stable_for_unknown_priority() {
        assertEquals(Duration.ofHours(8), TicketSla.of("UNKNOWN").firstResponse().abs());
        assertEquals(Duration.ofHours(24), TicketSla.of(null).resolve());
        assertTrue(TicketSla.of("P2").firstResponse().toMinutes() > 0);
    }
}

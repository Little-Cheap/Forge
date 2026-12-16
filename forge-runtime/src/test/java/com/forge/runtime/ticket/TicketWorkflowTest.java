package com.forge.runtime.ticket;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.forge.common.error.ForgeException;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TicketWorkflowTest {

    private static final UUID TENANT = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    private static final UUID REQUESTER = UUID.fromString("018f0000-0000-7000-8000-000000000103");
    private static final UUID AGENT = UUID.fromString("018f0000-0000-7000-8000-000000000102");
    private static final UUID OTHER_AGENT = UUID.fromString("018f0000-0000-7000-8000-000000000104");

    @Test
    void only_staff_can_claim_or_transition() {
        TenantContext member = context(REQUESTER, "member");
        TenantContext agent = context(AGENT, "operator");
        TicketView pending = ticket("pending", REQUESTER, null, null);

        assertThrows(ForgeException.class, () -> TicketWorkflow.requireStaff(member));
        assertDoesNotThrow(() -> TicketWorkflow.requireStaff(agent));
        assertThrows(ForgeException.class,
                () -> TicketWorkflow.validateTransition(pending, "in_progress", member, Instant.now()));
        assertDoesNotThrow(
                () -> TicketWorkflow.validateTransition(pending, "in_progress", agent, Instant.now()));
    }

    @Test
    void requester_can_confirm_and_reopen_own_ticket() {
        TenantContext member = context(REQUESTER, "member");
        Instant now = Instant.parse("2026-12-16T00:00:00Z");
        OffsetDateTime nowOffset = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        TicketView resolved = ticket("resolved", REQUESTER, null, nowOffset);
        TicketView closed = ticket("closed", REQUESTER, nowOffset, nowOffset);

        assertDoesNotThrow(
                () -> TicketWorkflow.validateTransition(resolved, "closed", member, now));
        assertDoesNotThrow(
                () -> TicketWorkflow.validateTransition(resolved, "in_progress", member, now));
        assertDoesNotThrow(
                () -> TicketWorkflow.validateTransition(closed, "in_progress", member, now));
        assertThrows(ForgeException.class,
                () -> TicketWorkflow.validateTransition(resolved, "in_progress", context(UUID.randomUUID(), "member"), now));
    }

    @Test
    void closed_ticket_cannot_reopen_after_seven_days() {
        TenantContext member = context(REQUESTER, "member");
        OffsetDateTime oldClose = OffsetDateTime.of(2026, 12, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        TicketView closed = ticket("closed", REQUESTER, oldClose, oldClose);

        ForgeException error = assertThrows(ForgeException.class,
                () -> TicketWorkflow.validateTransition(closed, "in_progress", member,
                        Instant.parse("2026-12-16T00:00:00Z")));
        assertTrue(error.getMessage().contains("7 天"));
    }

    @Test
    void requester_cannot_write_internal_comment() {
        TenantContext member = context(REQUESTER, "member");
        TicketView inProgress = ticket("in_progress", REQUESTER, null, null);

        assertThrows(ForgeException.class,
                () -> TicketWorkflow.validateComment(inProgress, member, "internal"));
        assertDoesNotThrow(
                () -> TicketWorkflow.validateComment(inProgress, member, "public"));
    }

    @Test
    void operator_can_only_assign_to_self_but_admin_can_assign_anyone() {
        TenantContext agent = context(AGENT, "operator");
        TenantContext admin = context(AGENT, "tenant_admin");
        TicketView pending = ticket("pending", REQUESTER, null, null);

        assertDoesNotThrow(() -> TicketWorkflow.validateAssign(pending, agent, AGENT));
        assertThrows(ForgeException.class,
                () -> TicketWorkflow.validateAssign(pending, agent, OTHER_AGENT));
        assertDoesNotThrow(() -> TicketWorkflow.validateAssign(pending, admin, OTHER_AGENT));
        assertDoesNotThrow(() -> TicketWorkflow.validateAssign(pending, admin, null));
    }

    @Test
    void first_public_agent_comment_counts_as_first_response() {
        TenantContext agent = context(AGENT, "operator");
        TenantContext member = context(REQUESTER, "member");
        TicketView pending = ticket("pending", REQUESTER, null, null);

        assertTrue(TicketWorkflow.firstPublicResponse(pending, agent, "public"));
        assertTrue(!TicketWorkflow.firstPublicResponse(pending, agent, "internal"));
        assertTrue(!TicketWorkflow.firstPublicResponse(pending, member, "public"));
    }

    private static TenantContext context(UUID userId, String... roles) {
        return new TenantContext(TENANT, userId, null, Set.of(roles), Set.of(),
                IsolationLevel.L0, "test-trace");
    }

    private static TicketView ticket(String status, UUID requester, OffsetDateTime closedAt,
                                     OffsetDateTime resolvedAt) {
        OffsetDateTime createdAt = OffsetDateTime.of(2026, 12, 15, 0, 0, 0, 0, ZoneOffset.UTC);
        return new TicketView(
                UUID.randomUUID().toString(), "T-20261215-TEST", "测试工单", null,
                "consult", "P2", status, "web_ask",
                requester.toString(), "演示员工", null,
                null, null, null, null,
                List.of(), createdAt.plusHours(8), createdAt.plusHours(24),
                null, resolvedAt, closedAt, 0, false,
                null, null, false, false,
                createdAt, createdAt);
    }
}

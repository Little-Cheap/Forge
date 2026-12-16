package com.forge.runtime.ticket;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/**
 * 工单状态机与角色约束，见 docs/product/04-v1-detailed-design.md 第 7.1 节。
 *
 * <p>P1 简化：审批接入前不允许进入 pending_approval；pending_confirm 可由坐席直接解决，
 * 避免引入没有真实审批单的假状态。所有判断集中在纯函数里，便于单测覆盖。
 */
public final class TicketWorkflow {

    public static final String OPERATOR = "operator";
    public static final String SERVICE_AGENT = "service_agent";
    public static final String TENANT_ADMIN = "tenant_admin";
    public static final String TENANT_OWNER = "tenant_owner";

    private static final Map<String, Set<String>> TRANSITIONS = Map.of(
            "pending", Set.of("in_progress", "closed", "transferred"),
            "in_progress", Set.of("pending_confirm", "resolved", "transferred"),
            "pending_approval", Set.of("in_progress", "pending_confirm"),
            "pending_confirm", Set.of("resolved", "in_progress"),
            "resolved", Set.of("closed", "in_progress"),
            "closed", Set.of("in_progress"),
            "transferred", Set.of());

    private static final Set<String> ACTIVE_STATUSES =
            Set.of("pending", "in_progress", "pending_approval", "pending_confirm");

    private TicketWorkflow() {
    }

    public static boolean isStaff(TenantContext context) {
        return context != null && (context.hasRole(OPERATOR) || context.hasRole(SERVICE_AGENT)
                || isAdmin(context));
    }

    public static boolean isAdmin(TenantContext context) {
        return context != null && (context.hasRole(TENANT_ADMIN) || context.hasRole(TENANT_OWNER));
    }

    public static void requireStaff(TenantContext context) {
        if (!isStaff(context)) {
            throw ForgeException.forbidden("需要坐席或租户管理员角色才能处理工单");
        }
    }

    public static boolean canView(TicketView ticket, TenantContext context) {
        if (ticket == null || context == null) {
            return false;
        }
        return isStaff(context) || ticket.requesterId().equals(String.valueOf(context.userId()));
    }

    public static boolean isActive(String status) {
        return ACTIVE_STATUSES.contains(status);
    }

    public static void validateTransition(TicketView ticket, String target, TenantContext context,
                                           Instant now) {
        if (ticket.status().equals(target)) {
            throw invalid("工单已经处于目标状态");
        }
        Set<String> allowed = TRANSITIONS.getOrDefault(ticket.status(), Set.of());
        if (!allowed.contains(target)) {
            throw invalid("不允许从 " + ticket.status() + " 流转到 " + target);
        }

        boolean staff = isStaff(context);
        boolean requester = ticket.requesterId().equals(String.valueOf(context.userId()));
        if (!staff && !requester) {
            throw ForgeException.forbidden("无权变更该工单状态");
        }

        if (!staff) {
            // 普通提交人只能确认结果、表示未解决或重开，不能领取/转出/关闭无效工单。
            boolean requesterAllowed = switch (target) {
                case "resolved" -> "pending_confirm".equals(ticket.status());
                case "closed" -> "resolved".equals(ticket.status());
                case "in_progress" -> "pending_confirm".equals(ticket.status())
                        || "resolved".equals(ticket.status())
                        || "closed".equals(ticket.status());
                default -> false;
            };
            if (!requesterAllowed) {
                throw ForgeException.forbidden("普通提交人只能确认解决、表示未解决或重开");
            }
        }

        if ("in_progress".equals(target) && ("resolved".equals(ticket.status())
                || "closed".equals(ticket.status()))) {
            if ("closed".equals(ticket.status()) && ticket.closedAt() != null
                    && ticket.closedAt().toInstant().plus(Duration.ofDays(7)).isBefore(now)) {
                throw invalid("工单关闭超过 7 天，请新建工单并关联原单");
            }
        }
    }

    public static void validateAssign(TicketView ticket, TenantContext context, java.util.UUID assigneeId) {
        requireStaff(context);
        if (!isActive(ticket.status())) {
            throw invalid("已解决/已关闭/已转出的工单不能重新指派，请先重开");
        }
        if (assigneeId != null && !isAdmin(context)
                && !assigneeId.equals(context.userId())) {
            throw ForgeException.forbidden("坐席只能领取或指派给自己，跨人指派需要租户管理员");
        }
        if (assigneeId == null && !isAdmin(context)) {
            throw ForgeException.forbidden("仅租户管理员可以退回队列");
        }
    }

    public static void validateComment(TicketView ticket, TenantContext context, String visibility) {
        boolean staff = isStaff(context);
        boolean requester = ticket.requesterId().equals(String.valueOf(context.userId()));
        if (!staff && !requester) {
            throw ForgeException.forbidden("无权评论该工单");
        }
        if (!staff) {
            if (!"public".equals(visibility)) {
                throw ForgeException.forbidden("普通提交人只能发表公开评论");
            }
            if (!isActive(ticket.status()) && !"resolved".equals(ticket.status())) {
                throw ForgeException.forbidden("工单已关闭，只能由坐席添加内部备注");
            }
        }
        if (staff && "closed".equals(ticket.status()) && !"internal".equals(visibility)) {
            throw invalid("已关闭工单只能添加内部备注");
        }
    }

    public static boolean firstPublicResponse(TicketView ticket, TenantContext context, String visibility) {
        return isStaff(context) && "public".equals(visibility) && ticket.firstRespondedAt() == null;
    }

    public static OffsetDateTime now() {
        return OffsetDateTime.now(java.time.ZoneOffset.UTC);
    }

    private static ForgeException invalid(String message) {
        return new ForgeException(ErrorCodes.TICKET_TRANSITION_INVALID, HttpStatus.CONFLICT, message);
    }
}

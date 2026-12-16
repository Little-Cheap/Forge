package com.forge.runtime.ticket;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.common.PageResponse;
import com.forge.contracts.identity.MemberView;
import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.db.TenantJdbc;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 工单闭环服务：创建（含问答转人工上下文）、筛选分页、详情、指派、状态流转、评论与 SLA。
 *
 * <p>所有租户数据访问都走 {@link TenantJdbc}，在同一事务内设置 RLS 上下文；
 * 工单、评论、事件三张表均启用 FORCE ROW LEVEL SECURITY。写操作审计由控制器在成功后调用
 * forge-api 内部审计接口，审计只记录资源 ID 与摘要，不记录评论正文。
 */
@Service
public class TicketService {

    private static final Logger log = LoggerFactory.getLogger(TicketService.class);
    private static final Set<String> QUEUES = Set.of("mine", "unassigned", "overdue", "all");
    private static final Set<String> STATUSES = Set.of("pending", "in_progress", "pending_approval",
            "pending_confirm", "resolved", "closed", "transferred");
    private static final Set<String> PRIORITIES = Set.of("P0", "P1", "P2", "P3");
    private static final Set<String> TYPES = Set.of("consult", "incident", "complaint", "request", "other");
    private static final Set<String> SOURCES = Set.of("web_ask", "feishu_dm", "feishu_group", "manual");
    private static final Set<String> SORTS = Set.of("sla", "updated");

    private static final String TICKET_COLUMNS = """
            id, ticket_no, title, description, type, priority, status, source,
            requester_id, requester_name, contact, assignee_id, assignee_name, group_name,
            session_id, tags, first_response_due_at, resolve_due_at, first_responded_at,
            resolved_at, closed_at, reopen_count, knowledge_gap, created_at, updated_at
            """;

    private final TenantJdbc tenantJdbc;
    private final TicketMemberClient memberClient;
    private final ObjectMapper objectMapper;

    public TicketService(TenantJdbc tenantJdbc, TicketMemberClient memberClient, ObjectMapper objectMapper) {
        this.tenantJdbc = tenantJdbc;
        this.memberClient = memberClient;
        this.objectMapper = objectMapper;
    }

    public TicketView create(AuditActor actor, CreateTicketRequest request) {
        TenantContext tenant = actor.tenant();
        UUID userId = requireUser(tenant);
        SessionContext session = null;
        if (request.sessionId() != null && !request.sessionId().isBlank()) {
            session = loadSessionContext(tenant, request.sessionId(), userId);
        } else {
            TicketWorkflow.requireStaff(tenant);
            if (request.title() == null || request.title().isBlank()) {
                throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "手工建单必须填写标题");
            }
        }

        String title = resolveTitle(request, session);
        String type = request.type() == null ? "consult" : request.type();
        String priority = request.priority() == null ? "P2" : request.priority();
        String source = session == null ? "manual" : "web_ask";
        String requesterName = memberClient.displayName(tenant, userId);
        Instant now = Instant.now();
        UUID ticketId = Uuid7.generate();
        String ticketNo = ticketNo(ticketId);
        String contextJson = writeJson(session == null ? Map.of() : session.context());
        SessionContext sessionContext = session;

        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.ticket
                        (id, tenant_id, ticket_no, title, description, type, priority, status, source,
                         requester_id, requester_name, contact, session_id, session_context, tags,
                         first_response_due_at, resolve_due_at, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?)
                    """,
                    ticketId, tenant.tenantId(), ticketNo, title, blankToNull(request.description()),
                    type, priority, source, userId, requesterName, blankToNull(request.contact()),
                    sessionContext == null ? null : sessionContext.sessionId(), contextJson,
                    writeJson(request.tags() == null ? List.of() : request.tags()),
                    TicketSla.toOffset(TicketSla.firstResponseDue(now, priority)),
                    TicketSla.toOffset(TicketSla.resolveDue(now, priority)),
                    TicketSla.toOffset(now), TicketSla.toOffset(now));
            jdbc.update("""
                    INSERT INTO rt.ticket_event
                        (id, tenant_id, ticket_id, type, actor_id, actor_name, from_status, to_status, detail)
                    VALUES (?, ?, ?, 'created', ?, ?, NULL, 'pending', ?::jsonb)
                    """, Uuid7.generate(), tenant.tenantId(), ticketId, userId, requesterName,
                    writeJson(Map.of("type", type, "priority", priority, "source", source,
                            "sessionId", sessionContext == null ? "" : sessionContext.sessionId())));
            if (sessionContext != null) {
                int updated = jdbc.update("""
                        UPDATE rt.session
                           SET ticket_id = ?, mode = 'human', updated_at = now()
                         WHERE id = ? AND tenant_id = ? AND user_id = ? AND status = 'active'
                        """, ticketId, sessionContext.sessionId(), tenant.tenantId(), userId);
                if (updated == 0) {
                    throw ForgeException.notFound(ErrorCodes.SESSION_NOT_FOUND, "会话不存在");
                }
            }
            return null;
        });
        return requireTicket(tenant, ticketId);
    }

    /**
     * 渠道转工单：来源为 feishu_dm / feishu_group，提交人由渠道身份映射确定。
     * 群 ID、群名、消息 ID 与消息链接一并写入 session_context，便于坐席还原上下文。
     */
    public TicketView createFromChannel(TenantContext tenant, ChannelTicketRequest request) {
        UUID userId = request.userId();
        SessionContext session = null;
        if (request.sessionId() != null && !request.sessionId().isBlank()) {
            try {
                session = loadSessionContext(tenant, request.sessionId(), userId);
            } catch (ForgeException ex) {
                // 群聊卡片可能被同群其他成员点击；会话不属于当前成员时丢弃会话上下文，
                // 仅保留群 ID 与消息链接，避免跨成员读取会话内容。
                session = null;
            }
        }
        String title = request.title() == null || request.title().isBlank()
                ? resolveTitle(new CreateTicketRequest(null, null, null, null, null, null, null), session)
                : abbreviate(request.title().strip(), 200);
        String type = request.type() == null ? "consult" : request.type();
        String priority = request.priority() == null ? "P2" : request.priority();
        String requesterName = memberClient.displayName(tenant, userId);
        Instant now = Instant.now();
        UUID ticketId = Uuid7.generate();
        String ticketNo = ticketNo(ticketId);

        Map<String, Object> context = new LinkedHashMap<>();
        if (session != null) {
            context.putAll(session.context());
        }
        context.put("channel", request.source());
        context.put("chatId", blankToNull(request.chatId()) == null ? "" : request.chatId().strip());
        context.put("chatName", blankToNull(request.chatName()) == null ? "" : request.chatName().strip());
        context.put("messageId", blankToNull(request.messageId()) == null ? "" : request.messageId().strip());
        context.put("messageLink",
                blankToNull(request.messageLink()) == null ? "" : request.messageLink().strip());
        context.put("capturedAt", OffsetDateTime.now(ZoneOffset.UTC).toString());
        String contextJson = writeJson(context);
        SessionContext sessionContext = session;

        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.ticket
                        (id, tenant_id, ticket_no, title, description, type, priority, status, source,
                         requester_id, requester_name, session_id, session_context, tags,
                         first_response_due_at, resolve_due_at, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?, ?, ?, ?::jsonb, '[]'::jsonb, ?, ?, ?, ?)
                    """,
                    ticketId, tenant.tenantId(), ticketNo, title, blankToNull(request.description()),
                    type, priority, request.source(), userId, requesterName,
                    sessionContext == null ? null : sessionContext.sessionId(), contextJson,
                    TicketSla.toOffset(TicketSla.firstResponseDue(now, priority)),
                    TicketSla.toOffset(TicketSla.resolveDue(now, priority)),
                    TicketSla.toOffset(now), TicketSla.toOffset(now));
            jdbc.update("""
                    INSERT INTO rt.ticket_event
                        (id, tenant_id, ticket_id, type, actor_id, actor_name, from_status, to_status, detail)
                    VALUES (?, ?, ?, 'created', ?, ?, NULL, 'pending', ?::jsonb)
                    """, Uuid7.generate(), tenant.tenantId(), ticketId, userId, requesterName,
                    writeJson(Map.of("type", type, "priority", priority, "source", request.source(),
                            "chatId", context.get("chatId"), "messageId", context.get("messageId"))));
            if (sessionContext != null) {
                int updated = jdbc.update("""
                        UPDATE rt.session
                           SET ticket_id = ?, mode = 'human', updated_at = now()
                         WHERE id = ? AND tenant_id = ? AND user_id = ? AND status = 'active'
                        """, ticketId, sessionContext.sessionId(), tenant.tenantId(), userId);
                if (updated == 0) {
                    throw ForgeException.notFound(ErrorCodes.SESSION_NOT_FOUND, "会话不存在");
                }
            }
            return null;
        });
        return requireTicket(tenant, ticketId);
    }

    public PageResponse<TicketView> list(TenantContext tenant, String queue, String status, String priority,
                                         String type, String source, String assigneeId, String sort,
                                         int pageSize, String pageToken) {
        UUID userId = requireUser(tenant);
        String effectiveQueue = blankToNull(queue) == null ? "mine" : queue;
        if (!QUEUES.contains(effectiveQueue)) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "未知队列：" + queue);
        }
        validateEnum(STATUSES, status, "状态");
        validateEnum(PRIORITIES, priority, "优先级");
        validateEnum(TYPES, type, "类型");
        validateEnum(SOURCES, source, "来源");
        String effectiveSort = blankToNull(sort) == null ? "sla" : sort;
        if (!SORTS.contains(effectiveSort)) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "排序只支持 sla 或 updated");
        }

        int limit = Math.min(Math.max(pageSize, 1), 100);
        boolean staff = TicketWorkflow.isStaff(tenant);
        if (!staff && ("unassigned".equals(effectiveQueue) || "all".equals(effectiveQueue))) {
            throw ForgeException.forbidden("普通用户只能查看自己提交的工单");
        }

        StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(tenant.tenantId());
        if (!staff) {
            where.append(" AND requester_id = ?");
            params.add(userId);
        } else if ("mine".equals(effectiveQueue)) {
            where.append(" AND assignee_id = ?");
            params.add(userId);
        } else if ("unassigned".equals(effectiveQueue)) {
            where.append(" AND assignee_id IS NULL AND status = 'pending'");
        } else if ("overdue".equals(effectiveQueue)) {
            where.append(" AND status IN ('pending','in_progress','pending_approval','pending_confirm')")
                    .append(" AND resolve_due_at < now()");
        }
        if (!staff && "overdue".equals(effectiveQueue)) {
            where.append(" AND status IN ('pending','in_progress','pending_approval','pending_confirm')")
                    .append(" AND resolve_due_at < now()");
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND status = ?");
            params.add(status);
        }
        if (priority != null && !priority.isBlank()) {
            where.append(" AND priority = ?");
            params.add(priority);
        }
        if (type != null && !type.isBlank()) {
            where.append(" AND type = ?");
            params.add(type);
        }
        if (source != null && !source.isBlank()) {
            where.append(" AND source = ?");
            params.add(source);
        }
        if (assigneeId != null && !assigneeId.isBlank() && staff) {
            UUID assignee;
            try {
                assignee = UUID.fromString(assigneeId);
            } catch (RuntimeException ex) {
                throw ForgeException.badRequest(ErrorCodes.TICKET_ASSIGNEE_INVALID, "处理人 ID 不合法");
            }
            where.append(" AND assignee_id = ?");
            params.add(assignee);
        }

        String orderBy = "sla".equals(effectiveSort)
                ? " ORDER BY resolve_due_at ASC, id ASC"
                : " ORDER BY updated_at DESC, id DESC";
        StringBuilder sql = new StringBuilder("SELECT ").append(TICKET_COLUMNS)
                .append(" FROM rt.ticket").append(where);
        List<Object> pageParams = new ArrayList<>(params);
        Cursor cursor = decodeCursor(pageToken, effectiveSort);
        if (cursor != null) {
            if ("sla".equals(effectiveSort)) {
                sql.append(" AND (resolve_due_at, id) > (?, ?)");
            } else {
                sql.append(" AND (updated_at, id) < (?, ?)");
            }
            pageParams.add(cursor.at());
            pageParams.add(cursor.id());
        }
        sql.append(orderBy).append(" LIMIT ?");
        pageParams.add(limit + 1);

        OffsetDateTime now = TicketWorkflow.now();
        List<TicketView> rows = tenantJdbc.read(tenant, jdbc ->
                jdbc.query(sql.toString(), (rs, rowNum) -> toTicketView(rs, now), pageParams.toArray()));
        boolean hasMore = rows.size() > limit;
        List<TicketView> items = hasMore ? new ArrayList<>(rows.subList(0, limit)) : rows;
        String nextToken = hasMore && !items.isEmpty()
                ? encodeCursor(items.get(items.size() - 1), effectiveSort) : null;
        Long total = tenantJdbc.read(tenant, jdbc ->
                jdbc.queryForObject("SELECT count(*) FROM rt.ticket" + where, Long.class, params.toArray()));
        return new PageResponse<>(items, nextToken, total);
    }

    public TicketStats stats(TenantContext tenant) {
        UUID userId = requireUser(tenant);
        boolean staff = TicketWorkflow.isStaff(tenant);
        String scope = staff ? "" : " AND requester_id = ?";
        Object[] params = staff ? new Object[]{tenant.tenantId()} : new Object[]{tenant.tenantId(), userId};
        return tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject("""
                        SELECT
                            count(*) FILTER (WHERE status = 'pending') AS pending,
                            count(*) FILTER (WHERE status IN
                                ('pending','in_progress','pending_approval','pending_confirm')
                                AND resolve_due_at < now()) AS overdue,
                            count(*) FILTER (WHERE status IN ('resolved','closed')
                                AND resolved_at >= date_trunc('day', now())) AS resolved_today,
                            avg(EXTRACT(EPOCH FROM (first_responded_at - created_at)) / 60)
                                FILTER (WHERE first_responded_at IS NOT NULL
                                    AND created_at >= now() - interval '30 days') AS avg_first_response,
                            count(*) AS total
                          FROM rt.ticket
                         WHERE tenant_id = ?
                        """ + scope,
                (rs, rowNum) -> new TicketStats(
                        rs.getLong("pending"),
                        rs.getLong("overdue"),
                        rs.getLong("resolved_today"),
                        numberToLong(rs.getObject("avg_first_response")),
                        rs.getLong("total")),
                params));
    }

    public TicketDetailView detail(TenantContext tenant, String ticketIdValue) {
        UUID ticketId = parseUuid(ticketIdValue, ErrorCodes.TICKET_NOT_FOUND, "工单不存在");
        TicketView ticket = requireVisible(tenant, ticketId);
        boolean staff = TicketWorkflow.isStaff(tenant);
        OffsetDateTime now = TicketWorkflow.now();
        String commentSql = """
                SELECT id, ticket_id, author_id, author_name, visibility, body, created_at
                  FROM rt.ticket_comment
                 WHERE tenant_id = ? AND ticket_id = ?
                """ + (staff ? "" : " AND visibility = 'public'") + " ORDER BY created_at, id";
        List<TicketCommentView> comments = tenantJdbc.read(tenant, jdbc -> jdbc.query(commentSql,
                (rs, rowNum) -> toCommentView(rs),
                tenant.tenantId(), ticketId));
        String eventSql = """
                SELECT id, ticket_id, type, actor_id, actor_name, from_status, to_status,
                       detail::text AS detail, created_at
                  FROM rt.ticket_event
                 WHERE tenant_id = ? AND ticket_id = ?
                """ + (staff ? "" : " AND NOT (type = 'commented' AND detail->>'visibility' = 'internal')")
                + " ORDER BY created_at, id";
        List<TicketEventView> events = tenantJdbc.read(tenant, jdbc -> jdbc.query(eventSql,
                (rs, rowNum) -> toEventView(rs, staff),
                tenant.tenantId(), ticketId));
        Map<String, Object> context = tenantJdbc.read(tenant, jdbc -> {
            List<String> json = jdbc.query("""
                            SELECT session_context::text AS context
                              FROM rt.ticket
                             WHERE tenant_id = ? AND id = ?
                            """,
                    (rs, rowNum) -> rs.getString("context"), tenant.tenantId(), ticketId);
            return json.isEmpty() ? Map.<String, Object>of() : readJsonMap(json.get(0));
        });
        return new TicketDetailView(ticket, context, comments, events);
    }

    public TicketView assign(TenantContext tenant, String ticketIdValue, AssignTicketRequest request) {
        UUID ticketId = parseUuid(ticketIdValue, ErrorCodes.TICKET_NOT_FOUND, "工单不存在");
        TicketView ticket = requireVisible(tenant, ticketId);
        TicketWorkflow.validateAssign(ticket, tenant, request.assigneeId());

        UUID assigneeId = request.assigneeId();
        String assigneeName = null;
        if (assigneeId != null) {
            Optional<MemberView> member = memberClient.find(tenant, assigneeId);
            if (member.isEmpty() && !assigneeId.equals(tenant.userId())) {
                throw ForgeException.badRequest(ErrorCodes.TICKET_ASSIGNEE_INVALID,
                        "指派对象不存在或已停用");
            }
            assigneeName = member.map(MemberView::displayName)
                    .filter(name -> name != null && !name.isBlank())
                    .orElseGet(() -> memberClient.displayName(tenant, assigneeId));
        }
        String targetStatus = request.assigneeId() == null
                ? ("in_progress".equals(ticket.status()) ? "pending" : ticket.status())
                : ("pending".equals(ticket.status()) ? "in_progress" : ticket.status());
        String finalAssigneeName = assigneeName;
        String actorName = memberClient.displayName(tenant, tenant.userId());
        int updated = tenantJdbc.write(tenant, jdbc -> {
            int count = jdbc.update("""
                    UPDATE rt.ticket
                       SET assignee_id = ?, assignee_name = ?,
                           group_name = COALESCE(?, group_name),
                           status = ?, updated_at = now()
                     WHERE id = ? AND tenant_id = ? AND status = ?
                    """, assigneeId, finalAssigneeName, blankToNull(request.groupName()),
                    targetStatus, ticketId, tenant.tenantId(), ticket.status());
            if (count == 0) {
                throw conflict("工单已被其他人更新，请刷新后重试");
            }
            jdbc.update("""
                    INSERT INTO rt.ticket_event
                        (id, tenant_id, ticket_id, type, actor_id, actor_name, from_status, to_status, detail)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                    """, Uuid7.generate(), tenant.tenantId(), ticketId,
                    assigneeId == null ? "unassigned" : "assigned",
                    tenant.userId(), actorName,
                    ticket.status(), targetStatus,
                    writeJson(Map.of("assigneeId", assigneeId == null ? "" : assigneeId.toString(),
                            "assigneeName", finalAssigneeName == null ? "" : finalAssigneeName,
                            "note", blankToNull(request.note()) == null ? "" : request.note())));
            return count;
        });
        if (updated == 0) {
            throw conflict("工单已被其他人更新，请刷新后重试");
        }
        return requireTicket(tenant, ticketId);
    }

    public TicketView transition(TenantContext tenant, String ticketIdValue, TransitionTicketRequest request) {
        UUID ticketId = parseUuid(ticketIdValue, ErrorCodes.TICKET_NOT_FOUND, "工单不存在");
        TicketView ticket = requireVisible(tenant, ticketId);
        Instant now = Instant.now();
        TicketWorkflow.validateTransition(ticket, request.status(), tenant, now);

        OffsetDateTime nowOffset = TicketSla.toOffset(now);
        int reopenCount = ticket.reopenCount();
        boolean reopen = "in_progress".equals(request.status())
                && ("resolved".equals(ticket.status()) || "closed".equals(ticket.status()));
        if (reopen) {
            reopenCount += 1;
        }
        final int finalReopenCount = reopenCount;
        String note = blankToNull(request.note());
        String actorName = memberClient.displayName(tenant, tenant.userId());
        int updated = tenantJdbc.write(tenant, jdbc -> {
            int count = jdbc.update("""
                    UPDATE rt.ticket
                       SET status = ?,
                           resolved_at = CASE
                               WHEN ? = 'resolved' THEN ?
                               WHEN ? = 'in_progress' AND ? IN ('resolved','closed') THEN NULL
                               ELSE resolved_at END,
                           closed_at = CASE
                               WHEN ? = 'closed' THEN ?
                               WHEN ? = 'in_progress' AND ? IN ('resolved','closed') THEN NULL
                               ELSE closed_at END,
                           reopen_count = ?,
                           updated_at = ?
                     WHERE id = ? AND tenant_id = ? AND status = ?
                    """,
                    request.status(),
                    request.status(), nowOffset,
                    request.status(), ticket.status(),
                    request.status(), nowOffset,
                    request.status(), ticket.status(),
                    finalReopenCount,
                    nowOffset,
                    ticketId, tenant.tenantId(), ticket.status());
            if (count == 0) {
                throw conflict("工单已被其他人更新，请刷新后重试");
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("note", note == null ? "" : note);
            detail.put("reopenCount", finalReopenCount);
            jdbc.update("""
                    INSERT INTO rt.ticket_event
                        (id, tenant_id, ticket_id, type, actor_id, actor_name, from_status, to_status, detail)
                    VALUES (?, ?, ?, 'status_changed', ?, ?, ?, ?, ?::jsonb)
                    """, Uuid7.generate(), tenant.tenantId(), ticketId, tenant.userId(),
                    actorName, ticket.status(), request.status(), writeJson(detail));
            return count;
        });
        if (updated == 0) {
            throw conflict("工单已被其他人更新，请刷新后重试");
        }
        return requireTicket(tenant, ticketId);
    }

    public TicketCommentView comment(TenantContext tenant, String ticketIdValue,
                                     CreateTicketCommentRequest request) {
        UUID ticketId = parseUuid(ticketIdValue, ErrorCodes.TICKET_NOT_FOUND, "工单不存在");
        TicketView ticket = requireVisible(tenant, ticketId);
        String visibility = blankToNull(request.visibility()) == null ? "public" : request.visibility();
        TicketWorkflow.validateComment(ticket, tenant, visibility);
        String body = request.body() == null ? "" : request.body().strip();
        if (body.isEmpty()) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "评论内容不能为空");
        }
        UUID commentId = Uuid7.generate();
        String authorName = memberClient.displayName(tenant, tenant.userId());
        boolean firstResponse = TicketWorkflow.firstPublicResponse(ticket, tenant, visibility);
        OffsetDateTime now = TicketWorkflow.now();

        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.ticket_comment
                        (id, tenant_id, ticket_id, author_id, author_name, visibility, body, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, commentId, tenant.tenantId(), ticketId, tenant.userId(), authorName,
                    visibility, body, now);
            jdbc.update("""
                    UPDATE rt.ticket
                       SET updated_at = ?,
                           first_responded_at = COALESCE(first_responded_at,
                               CASE WHEN ?::boolean THEN ? ELSE NULL END)
                     WHERE id = ? AND tenant_id = ?
                    """, now, firstResponse, now, ticketId, tenant.tenantId());
            jdbc.update("""
                    INSERT INTO rt.ticket_event
                        (id, tenant_id, ticket_id, type, actor_id, actor_name, from_status, to_status, detail)
                    VALUES (?, ?, ?, 'commented', ?, ?, ?, ?, ?::jsonb)
                    """, Uuid7.generate(), tenant.tenantId(), ticketId, tenant.userId(), authorName,
                    ticket.status(), ticket.status(),
                    writeJson(Map.of("visibility", visibility, "length", body.length(),
                            "firstResponse", firstResponse)));
            return null;
        });
        return new TicketCommentView(commentId.toString(), ticketId.toString(), tenant.userId().toString(),
                authorName, visibility, body, now);
    }

    public List<MemberView> assignees(TenantContext tenant) {
        TicketWorkflow.requireStaff(tenant);
        return memberClient.list(tenant);
    }

    private SessionContext loadSessionContext(TenantContext tenant, String sessionIdValue, UUID userId) {
        UUID sessionId = parseUuid(sessionIdValue, ErrorCodes.SESSION_NOT_FOUND, "会话不存在");
        return tenantJdbc.read(tenant, jdbc -> {
            List<Map<String, Object>> sessions = jdbc.query("""
                            SELECT id, title, channel FROM rt.session
                             WHERE id = ? AND tenant_id = ? AND user_id = ? AND status = 'active'
                            """,
                    (rs, rowNum) -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("id", rs.getString("id"));
                        row.put("title", rs.getString("title"));
                        row.put("channel", rs.getString("channel"));
                        return row;
                    }, sessionId, tenant.tenantId(), userId);
            if (sessions.isEmpty()) {
                throw ForgeException.notFound(ErrorCodes.SESSION_NOT_FOUND, "会话不存在");
            }
            List<Map<String, Object>> messages = jdbc.query("""
                            SELECT role, content, citations::text AS citations, created_at
                              FROM rt.session_message
                             WHERE tenant_id = ? AND session_id = ?
                               AND role IN ('user','assistant')
                             ORDER BY created_at DESC, id DESC
                             LIMIT 8
                            """,
                    (rs, rowNum) -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("role", rs.getString("role"));
                        row.put("content", rs.getString("content"));
                        row.put("citations", readJsonList(rs.getString("citations")));
                        row.put("createdAt", String.valueOf(rs.getObject("created_at", OffsetDateTime.class)));
                        return row;
                    }, tenant.tenantId(), sessionId);
            Collections.reverse(messages);
            Map<String, Object> context = new LinkedHashMap<>(sessions.get(0));
            context.put("sessionId", sessionId.toString());
            context.put("messages", messages);
            context.put("question", lastContent(messages, "user"));
            context.put("answer", lastContent(messages, "assistant"));
            context.put("citations", lastCitations(messages));
            context.put("capturedAt", OffsetDateTime.now(ZoneOffset.UTC).toString());
            return new SessionContext(sessionId, context);
        });
    }

    private TicketView requireTicket(TenantContext tenant, UUID ticketId) {
        return tenantJdbc.read(tenant, jdbc -> {
            List<TicketView> rows = jdbc.query("SELECT " + TICKET_COLUMNS
                            + " FROM rt.ticket WHERE id = ? AND tenant_id = ?",
                    (rs, rowNum) -> toTicketView(rs, TicketWorkflow.now()),
                    ticketId, tenant.tenantId());
            if (rows.isEmpty()) {
                throw ForgeException.notFound(ErrorCodes.TICKET_NOT_FOUND, "工单不存在");
            }
            return rows.get(0);
        });
    }

    private TicketView requireVisible(TenantContext tenant, UUID ticketId) {
        TicketView ticket = requireTicket(tenant, ticketId);
        if (!TicketWorkflow.canView(ticket, tenant)) {
            throw ForgeException.notFound(ErrorCodes.TICKET_NOT_FOUND, "工单不存在");
        }
        return ticket;
    }

    private String resolveTitle(CreateTicketRequest request, SessionContext session) {
        if (request.title() != null && !request.title().isBlank()) {
            return abbreviate(request.title().strip(), 200);
        }
        if (session != null) {
            Object question = session.context().get("question");
            if (question != null && !String.valueOf(question).isBlank()) {
                return abbreviate(String.valueOf(question), 80);
            }
            Object title = session.context().get("title");
            if (title != null && !String.valueOf(title).isBlank() && !"新会话".equals(String.valueOf(title))) {
                return abbreviate(String.valueOf(title), 200);
            }
        }
        return "手工创建的工单";
    }

    private static String lastContent(List<Map<String, Object>> messages, String role) {
        for (int i = messages.size() - 1; i >= 0; i -= 1) {
            if (role.equals(messages.get(i).get("role"))) {
                return String.valueOf(messages.get(i).get("content"));
            }
        }
        return "";
    }

    @SuppressWarnings("unchecked")
    private static List<Object> lastCitations(List<Map<String, Object>> messages) {
        for (int i = messages.size() - 1; i >= 0; i -= 1) {
            Object citations = messages.get(i).get("citations");
            if (citations instanceof List<?> list && !list.isEmpty()) {
                return (List<Object>) list;
            }
        }
        return List.of();
    }

    private TicketView toTicketView(ResultSet rs, OffsetDateTime now) throws SQLException {
        OffsetDateTime firstResponseDue = rs.getObject("first_response_due_at", OffsetDateTime.class);
        OffsetDateTime resolveDue = rs.getObject("resolve_due_at", OffsetDateTime.class);
        OffsetDateTime firstResponded = rs.getObject("first_responded_at", OffsetDateTime.class);
        OffsetDateTime resolved = rs.getObject("resolved_at", OffsetDateTime.class);
        OffsetDateTime closed = rs.getObject("closed_at", OffsetDateTime.class);
        String status = rs.getString("status");
        boolean active = TicketWorkflow.isActive(status);
        Long firstRemaining = firstResponded == null && active
                ? TicketSla.remainingSeconds(firstResponseDue, now.toInstant()) : null;
        Long resolveRemaining = resolved == null && closed == null && active
                ? TicketSla.remainingSeconds(resolveDue, now.toInstant()) : null;
        boolean firstBreached = firstResponded == null && firstResponseDue != null
                && firstResponseDue.isBefore(now);
        boolean resolveBreached = resolveDue != null && (resolved != null
                ? resolved.isAfter(resolveDue) : now.isAfter(resolveDue));
        return new TicketView(
                rs.getString("id"),
                rs.getString("ticket_no"),
                rs.getString("title"),
                rs.getString("description"),
                rs.getString("type"),
                rs.getString("priority"),
                status,
                rs.getString("source"),
                rs.getString("requester_id"),
                rs.getString("requester_name"),
                rs.getString("contact"),
                rs.getString("assignee_id"),
                rs.getString("assignee_name"),
                rs.getString("group_name"),
                rs.getString("session_id"),
                readJsonStringList(rs.getString("tags")),
                firstResponseDue,
                resolveDue,
                firstResponded,
                resolved,
                closed,
                rs.getInt("reopen_count"),
                rs.getBoolean("knowledge_gap"),
                firstRemaining,
                resolveRemaining,
                firstBreached,
                resolveBreached,
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private TicketCommentView toCommentView(ResultSet rs) throws SQLException {
        return new TicketCommentView(
                rs.getString("id"),
                rs.getString("ticket_id"),
                rs.getString("author_id"),
                rs.getString("author_name"),
                rs.getString("visibility"),
                rs.getString("body"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private TicketEventView toEventView(ResultSet rs, boolean staff) throws SQLException {
        Map<String, Object> detail = readJsonMap(rs.getString("detail"));
        if (!staff) {
            // 流转/指派说明按内部信息处理，提交人只看到状态与处理人，不看到内部备注。
            detail = new LinkedHashMap<>(detail);
            detail.remove("note");
        }
        return new TicketEventView(
                rs.getString("id"),
                rs.getString("ticket_id"),
                rs.getString("type"),
                rs.getString("actor_id"),
                rs.getString("actor_name"),
                rs.getString("from_status"),
                rs.getString("to_status"),
                detail,
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private List<String> readJsonStringList(String json) {
        return readJsonList(json).stream().map(String::valueOf).toList();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "工单数据序列化失败", ex);
        }
    }

    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception ex) {
            log.warn("工单 JSON 解析失败，返回空对象", ex);
            return Map.of();
        }
    }

    private List<Object> readJsonList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<Object>>() {
            });
        } catch (Exception ex) {
            log.warn("工单引用解析失败，返回空列表", ex);
            return List.of();
        }
    }

    private static UUID requireUser(TenantContext tenant) {
        if (tenant.userId() == null) {
            throw new ForgeException(ErrorCodes.UNAUTHORIZED, HttpStatus.UNAUTHORIZED, "缺少用户身份");
        }
        return tenant.userId();
    }

    private static UUID parseUuid(String value, String code, String message) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException ex) {
            throw ForgeException.notFound(code, message);
        }
    }

    private static void validateEnum(Set<String> allowed, String value, String label) {
        if (value != null && !value.isBlank() && !allowed.contains(value)) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "未知" + label + "：" + value);
        }
    }

    private static String ticketNo(UUID ticketId) {
        String suffix = ticketId.toString().replace("-", "").substring(0, 8).toUpperCase();
        return "T-" + LocalDate.now(ZoneOffset.UTC).format(DateTimeFormatter.BASIC_ISO_DATE) + "-" + suffix;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String abbreviate(String value, int max) {
        String compact = value.replaceAll("\\s+", " ").strip();
        return compact.length() <= max ? compact : compact.substring(0, max);
    }

    private static ForgeException conflict(String message) {
        return new ForgeException(ErrorCodes.TICKET_TRANSITION_INVALID, HttpStatus.CONFLICT, message);
    }

    private static Long numberToLong(Object value) {
        return value instanceof Number number ? Math.round(number.doubleValue()) : null;
    }

    private static String encodeCursor(TicketView ticket, String sort) {
        OffsetDateTime at = "updated".equals(sort) ? ticket.updatedAt() : ticket.resolveDueAt();
        // 使用完整 Instant 精度（含微秒），避免同毫秒内多张工单导致游标重复返回。
        String raw = at.toInstant() + "|" + ticket.id();
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static Cursor decodeCursor(String token, String sort) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            int separator = raw.indexOf('|');
            Instant at = Instant.parse(raw.substring(0, separator));
            UUID id = UUID.fromString(raw.substring(separator + 1));
            return new Cursor(OffsetDateTime.ofInstant(at, ZoneOffset.UTC), id);
        } catch (RuntimeException ex) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_PAGE_TOKEN, "pageToken 不合法");
        }
    }

    private record Cursor(OffsetDateTime at, UUID id) {
    }

    private record SessionContext(UUID sessionId, Map<String, Object> context) {
    }
}

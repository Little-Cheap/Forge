package com.forge.runtime.ask;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.audit.AuditClient;
import com.forge.runtime.config.AskProperties;
import com.forge.runtime.db.TenantJdbc;
import com.forge.runtime.gateway.ModelGatewayClient;
import com.forge.runtime.knowledge.DocumentService;
import com.forge.runtime.knowledge.RetrievalHit;
import com.forge.runtime.knowledge.RetrievalResponse;
import com.forge.runtime.knowledge.RetrieveRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 问答闭环：查询会话归属 → 写入用户消息 → 检索 → 组装上下文 → 模型流式生成 → 持久化答案与引用。
 * 检索为空时走明确兜底，不调用模型编造答案。
 */
@Service
public class AskService {

    private static final Logger log = LoggerFactory.getLogger(AskService.class);
    static final String FALLBACK_ANSWER =
            "知识库中没有找到可靠依据，暂时无法给出确定答案。你可以换一种问法，或联系知识库责任人补充相关文档。";

    private final TenantJdbc tenantJdbc;
    private final DocumentService documentService;
    private final ModelGatewayClient gatewayClient;
    private final AnswerPromptBuilder promptBuilder;
    private final AskProperties properties;
    private final AuditClient auditClient;
    private final ObjectMapper objectMapper;

    public AskService(TenantJdbc tenantJdbc, DocumentService documentService, ModelGatewayClient gatewayClient,
                      AnswerPromptBuilder promptBuilder, AskProperties properties, AuditClient auditClient,
                      ObjectMapper objectMapper) {
        this.tenantJdbc = tenantJdbc;
        this.documentService = documentService;
        this.gatewayClient = gatewayClient;
        this.promptBuilder = promptBuilder;
        this.properties = properties;
        this.auditClient = auditClient;
        this.objectMapper = objectMapper;
    }

    public List<AskSessionView> listSessions(TenantContext tenant, int pageSize) {
        int limit = Math.min(Math.max(pageSize, 1), 100);
        UUID userId = requireUser(tenant);
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT s.id, s.title, s.channel, s.status, s.mode, s.ticket_id,
                               s.last_active_at, s.created_at,
                               (SELECT count(*) FROM rt.session_message m
                                 WHERE m.session_id = s.id AND m.tenant_id = s.tenant_id) AS message_count
                          FROM rt.session s
                         WHERE s.tenant_id = ? AND s.user_id = ? AND s.status = 'active'
                         ORDER BY s.last_active_at DESC
                         LIMIT ?
                        """,
                        (rs, rowNum) -> toSessionView(rs),
                        tenant.tenantId(), userId, limit));
    }

    public AskSessionView createSession(TenantContext tenant, CreateSessionRequest request) {
        UUID userId = requireUser(tenant);
        UUID sessionId = Uuid7.generate();
        String title = request.title() == null || request.title().isBlank()
                ? "新会话" : request.title().strip();
        String channel = request.channel() == null || request.channel().isBlank()
                ? "web" : request.channel();
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.session
                        (id, tenant_id, user_id, agent_id, agent_version_id, channel, title, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'active')
                    """, sessionId, tenant.tenantId(), userId, properties.agentId(),
                    properties.agentVersionId(), channel, title);
            return null;
        });
        return getSession(tenant, sessionId.toString());
    }

    public AskSessionView getSession(TenantContext tenant, String sessionIdValue) {
        UUID sessionId = parseSessionId(sessionIdValue);
        UUID userId = requireUser(tenant);
        List<AskSessionView> views = tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT s.id, s.title, s.channel, s.status, s.mode, s.ticket_id,
                               s.last_active_at, s.created_at,
                               (SELECT count(*) FROM rt.session_message m
                                 WHERE m.session_id = s.id AND m.tenant_id = s.tenant_id) AS message_count
                          FROM rt.session s
                         WHERE s.id = ? AND s.tenant_id = ? AND s.user_id = ? AND s.status = 'active'
                        """,
                        (rs, rowNum) -> toSessionView(rs),
                        sessionId, tenant.tenantId(), userId));
        if (views.isEmpty()) {
            throw ForgeException.notFound(ErrorCodes.SESSION_NOT_FOUND, "会话不存在");
        }
        return views.get(0);
    }

    public AskSessionView updateSession(TenantContext tenant, String sessionIdValue, UpdateSessionRequest request) {
        UUID sessionId = parseSessionId(sessionIdValue);
        UUID userId = requireUser(tenant);
        int updated = tenantJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE rt.session
                   SET title = ?, updated_at = now()
                 WHERE id = ? AND tenant_id = ? AND user_id = ? AND status = 'active'
                """, request.title().strip(), sessionId, tenant.tenantId(), userId));
        if (updated == 0) {
            throw ForgeException.notFound(ErrorCodes.SESSION_NOT_FOUND, "会话不存在");
        }
        return getSession(tenant, sessionIdValue);
    }

    public void deleteSession(TenantContext tenant, String sessionIdValue) {
        UUID sessionId = parseSessionId(sessionIdValue);
        UUID userId = requireUser(tenant);
        int updated = tenantJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE rt.session
                   SET status = 'deleted', updated_at = now()
                 WHERE id = ? AND tenant_id = ? AND user_id = ? AND status = 'active'
                """, sessionId, tenant.tenantId(), userId));
        if (updated == 0) {
            throw ForgeException.notFound(ErrorCodes.SESSION_NOT_FOUND, "会话不存在");
        }
    }

    public List<AskMessageView> listMessages(TenantContext tenant, String sessionIdValue) {
        UUID sessionId = parseSessionId(sessionIdValue);
        UUID userId = requireUser(tenant);
        requireSession(tenant, sessionId, userId);
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id, session_id, role, content, citations::text AS citations,
                               confidence, status, model, mock, feedback, feedback_reason,
                               feedback_comment, latency_ms, created_at
                          FROM rt.session_message
                         WHERE tenant_id = ? AND session_id = ?
                         ORDER BY created_at, id
                        """,
                        (rs, rowNum) -> toMessageView(rs),
                        tenant.tenantId(), sessionId));
    }

    public PreparedAnswer prepare(AuditActor actor, String sessionIdValue, String question) {
        TenantContext tenant = actor.tenant();
        UUID sessionId = parseSessionId(sessionIdValue);
        AskSessionView session = getSession(tenant, sessionIdValue);
        String trimmed = question == null ? "" : question.strip();
        if (trimmed.isEmpty()) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "问题不能为空");
        }
        if (trimmed.length() > properties.maxQuestionChars()) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                    "问题不能超过 " + properties.maxQuestionChars() + " 字");
        }

        List<ModelGatewayClient.ChatMessage> history = loadHistory(tenant, sessionId);
        UUID userMessageId = Uuid7.generate();
        Instant startedAt = Instant.now();
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.session_message
                        (id, tenant_id, session_id, role, content, citations, status, request_id)
                    VALUES (?, ?, ?, 'user', ?, '[]'::jsonb, 'complete', ?)
                    """, userMessageId, tenant.tenantId(), sessionId, trimmed, actor.requestId());
            String title = session.title();
            String nextTitle = (title == null || title.isBlank() || "新会话".equals(title))
                    ? abbreviate(trimmed, 40) : title;
            jdbc.update("""
                    UPDATE rt.session
                       SET title = ?, last_active_at = now(), updated_at = now()
                     WHERE id = ? AND tenant_id = ?
                    """, nextTitle, sessionId, tenant.tenantId());
            return null;
        });

        RetrievalResponse retrieval = documentService.retrieve(tenant,
                new RetrieveRequest(trimmed, properties.maxCitations(), null));
        List<Citation> citations = new ArrayList<>();
        for (RetrievalHit hit : retrieval.hits()) {
            citations.add(new Citation(hit.index(), hit.chunkId(), hit.documentId(), hit.documentTitle(),
                    hit.kbId(), hit.kbName(), hit.seq(), snippet(hit.content(), 240), hit.score()));
        }
        List<ModelGatewayClient.ChatMessage> modelMessages =
                promptBuilder.build(trimmed, history, retrieval.hits());
        int inputTokens = (int) Math.max(1,
                modelMessages.stream().mapToLong(message -> message.content().length()).sum() / 4);
        ModelGatewayClient.GatewayStatus gateway = gatewayClient.status(tenant);
        boolean fallback = citations.isEmpty();
        return new PreparedAnswer(tenant, sessionId, userMessageId, trimmed, modelMessages, citations,
                retrieval.topScore(), fallback, gateway, inputTokens, startedAt);
    }

    public Flux<String> stream(PreparedAnswer prepared) {
        if (prepared.fallback()) {
            return Flux.just(FALLBACK_ANSWER);
        }
        return gatewayClient.streamChat(prepared.tenant(), prepared.modelMessages(), 0.2, 2048);
    }

    public Mono<AskAnswer> answerOnce(AuditActor actor, String sessionId, String question) {
        return Mono.fromCallable(() -> prepare(actor, sessionId, question))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(prepared -> stream(prepared)
                        .collect(Collectors.joining())
                        .flatMap(text -> Mono.fromCallable(() -> toAnswer(actor, prepared, text))
                                .subscribeOn(Schedulers.boundedElastic())));
    }

    public AskMessageView persist(AuditActor actor, PreparedAnswer prepared, String text) {
        TenantContext tenant = actor.tenant();
        int latencyMs = latency(prepared.startedAt());
        int outputTokens = Math.max(1, text.length() / 4);
        String confidence = prepared.confidence(properties.highConfidence(), properties.mediumConfidence());
        UUID messageId = Uuid7.generate();
        String citationsJson = writeCitations(prepared.citations());
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.session_message
                        (id, tenant_id, session_id, role, content, citations, confidence, status,
                         model, mock, latency_ms, token_in, token_out, request_id, fallback)
                    VALUES (?, ?, ?, 'assistant', ?, ?::jsonb, ?, 'complete', ?, ?, ?, ?, ?, ?, ?)
                    """, messageId, tenant.tenantId(), prepared.sessionId(), text, citationsJson,
                    confidence, prepared.gateway().provider(), prepared.gateway().mock(), latencyMs,
                    prepared.estimatedInputTokens(), outputTokens, actor.requestId(),
                    prepared.fallback());
            jdbc.update("""
                    UPDATE rt.session SET last_active_at = now(), updated_at = now()
                     WHERE id = ? AND tenant_id = ?
                    """, prepared.sessionId(), tenant.tenantId());
            return null;
        });
        auditClient.record(actor, "ask.message.send", "message", messageId.toString(),
                Map.of("sessionId", prepared.sessionId().toString(),
                        "citations", prepared.citations().size(),
                        "confidence", confidence,
                        "mock", prepared.gateway().mock(),
                        "latencyMs", latencyMs));
        return getMessage(tenant, messageId);
    }

    public void auditFailure(AuditActor actor, PreparedAnswer prepared, Throwable error) {
        auditClient.record(actor, "ask.message.send", "session", prepared.sessionId().toString(),
                "error", error instanceof ForgeException forge ? forge.getCode() : ErrorCodes.INTERNAL_ERROR,
                Map.of("sessionId", prepared.sessionId().toString()));
    }

    public AskMessageView feedback(AuditActor actor, String messageIdValue, FeedbackRequest request) {
        TenantContext tenant = actor.tenant();
        UUID messageId = parseMessageId(messageIdValue);
        UUID userId = requireUser(tenant);
        boolean negative = "negative".equals(request.rating());
        if (negative && (request.reason() == null || request.reason().isBlank())) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_FEEDBACK, "负反馈必须选择原因标签");
        }
        int updated = tenantJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE rt.session_message m
                   SET feedback = ?, feedback_reason = ?, feedback_comment = ?
                  FROM rt.session s
                 WHERE m.id = ? AND m.session_id = s.id
                   AND m.tenant_id = ? AND s.user_id = ?
                   AND m.role = 'assistant' AND m.status = 'complete'
                """, request.rating(), negative ? request.reason() : null,
                request.comment() == null || request.comment().isBlank() ? null : request.comment().strip(),
                messageId, tenant.tenantId(), userId));
        if (updated == 0) {
            throw ForgeException.notFound(ErrorCodes.MESSAGE_NOT_FOUND, "答案不存在或不可反馈");
        }
        auditClient.record(actor, "ask.feedback.submit", "message", messageId.toString(),
                Map.of("rating", request.rating(), "reason", String.valueOf(request.reason())));
        return getMessage(tenant, messageId);
    }

    private AskAnswer toAnswer(AuditActor actor, PreparedAnswer prepared, String text) {
        AskMessageView message = persist(actor, prepared, text);
        int latencyMs = message.latencyMs() == null ? latency(prepared.startedAt()) : message.latencyMs();
        int outputTokens = Math.max(1, text.length() / 4);
        return new AskAnswer(message.id(), prepared.sessionId().toString(), text, prepared.citations(),
                message.confidence(), prepared.fallback(), prepared.gateway().mock(),
                prepared.gateway().provider(), latencyMs,
                new AskAnswer.Usage(prepared.estimatedInputTokens(), outputTokens, true));
    }

    private AskMessageView getMessage(TenantContext tenant, UUID messageId) {
        List<AskMessageView> views = tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id, session_id, role, content, citations::text AS citations,
                               confidence, status, model, mock, feedback, feedback_reason,
                               feedback_comment, latency_ms, created_at
                          FROM rt.session_message
                         WHERE id = ? AND tenant_id = ?
                        """,
                        (rs, rowNum) -> toMessageView(rs),
                        messageId, tenant.tenantId()));
        if (views.isEmpty()) {
            throw ForgeException.notFound(ErrorCodes.MESSAGE_NOT_FOUND, "消息不存在");
        }
        return views.get(0);
    }

    private void requireSession(TenantContext tenant, UUID sessionId, UUID userId) {
        Long count = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject("""
                SELECT count(*) FROM rt.session
                 WHERE id = ? AND tenant_id = ? AND user_id = ? AND status = 'active'
                """, Long.class, sessionId, tenant.tenantId(), userId));
        if (count == null || count == 0) {
            throw ForgeException.notFound(ErrorCodes.SESSION_NOT_FOUND, "会话不存在");
        }
    }

    private List<ModelGatewayClient.ChatMessage> loadHistory(TenantContext tenant, UUID sessionId) {
        int limit = properties.historyMessages();
        if (limit <= 0) {
            return List.of();
        }
        List<ModelGatewayClient.ChatMessage> history = tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT role, content
                          FROM rt.session_message
                         WHERE tenant_id = ? AND session_id = ? AND role IN ('user','assistant')
                         ORDER BY created_at DESC, id DESC
                         LIMIT ?
                        """,
                        (rs, rowNum) -> new ModelGatewayClient.ChatMessage(
                                rs.getString("role"), rs.getString("content")),
                        tenant.tenantId(), sessionId, limit));
        List<ModelGatewayClient.ChatMessage> ordered = new ArrayList<>(history);
        Collections.reverse(ordered);
        return ordered;
    }

    private UUID requireUser(TenantContext tenant) {
        if (tenant.userId() == null) {
            throw new ForgeException(ErrorCodes.UNAUTHORIZED, HttpStatus.UNAUTHORIZED, "缺少用户身份");
        }
        return tenant.userId();
    }

    private static UUID parseSessionId(String value) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException ex) {
            throw ForgeException.notFound(ErrorCodes.SESSION_NOT_FOUND, "会话不存在");
        }
    }

    private static UUID parseMessageId(String value) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException ex) {
            throw ForgeException.notFound(ErrorCodes.MESSAGE_NOT_FOUND, "消息不存在");
        }
    }

    private String writeCitations(List<Citation> citations) {
        try {
            return objectMapper.writeValueAsString(citations);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "引用序列化失败", ex);
        }
    }

    private List<Citation> readCitations(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<Citation>>() {
            });
        } catch (Exception ex) {
            log.warn("引用解析失败，返回空引用", ex);
            return List.of();
        }
    }

    private AskMessageView toMessageView(ResultSet rs) throws SQLException {
        return new AskMessageView(
                rs.getString("id"),
                rs.getString("session_id"),
                rs.getString("role"),
                rs.getString("content"),
                readCitations(rs.getString("citations")),
                rs.getString("confidence"),
                rs.getString("status"),
                rs.getString("model"),
                rs.getBoolean("mock"),
                rs.getString("feedback"),
                rs.getString("feedback_reason"),
                rs.getString("feedback_comment"),
                (Integer) rs.getObject("latency_ms"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private static AskSessionView toSessionView(ResultSet rs) throws SQLException {
        return new AskSessionView(
                rs.getString("id"),
                rs.getString("title"),
                rs.getString("channel"),
                rs.getString("status"),
                rs.getString("mode"),
                rs.getString("ticket_id"),
                rs.getLong("message_count"),
                rs.getObject("last_active_at", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private static String snippet(String content, int max) {
        if (content == null) {
            return "";
        }
        String compact = content.replaceAll("\\s+", " ").strip();
        return compact.length() <= max ? compact : compact.substring(0, max) + "…";
    }

    private static String abbreviate(String value, int max) {
        String compact = value.replaceAll("\\s+", " ").strip();
        return compact.length() <= max ? compact : compact.substring(0, max);
    }

    private static int latency(Instant startedAt) {
        return (int) Math.min(Integer.MAX_VALUE, Duration.between(startedAt, Instant.now()).toMillis());
    }
}

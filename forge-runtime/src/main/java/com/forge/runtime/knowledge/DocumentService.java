package com.forge.runtime.knowledge;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.common.util.Hashes;
import com.forge.contracts.common.PageResponse;
import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.audit.AuditClient;
import com.forge.runtime.config.KnowledgeProperties;
import com.forge.runtime.db.TenantJdbc;
import com.forge.runtime.gateway.ModelGatewayClient;
import com.forge.runtime.security.RoleGuard;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.stereotype.Service;

/**
 * 文档上传、解析、分块、向量化与检索。
 *
 * <p>P1 同步摄取 txt/md：先在数据库登记文档，再调用模型网关批量向量化，最后一次性写入分块。
 * 失败会把文档置为 failed 并保留原因，不会写入半成品分块。
 */
@Service
public class DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);
    private static final List<String> SUPPORTED_EXTENSIONS = List.of(".txt", ".md");

    private final TenantJdbc tenantJdbc;
    private final ModelGatewayClient gatewayClient;
    private final KnowledgeProperties properties;
    private final AuditClient auditClient;

    public DocumentService(TenantJdbc tenantJdbc, ModelGatewayClient gatewayClient,
                           KnowledgeProperties properties, AuditClient auditClient) {
        this.tenantJdbc = tenantJdbc;
        this.gatewayClient = gatewayClient;
        this.properties = properties;
        this.auditClient = auditClient;
    }

    public DocumentView upload(AuditActor actor, String kbIdValue, String filename, byte[] bytes) {
        RoleGuard.requireKnowledgeAdmin(actor.tenant());
        UUID kbId = KnowledgeBaseService.parseUuid(kbIdValue, ErrorCodes.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在");
        TenantContext tenant = actor.tenant();
        KnowledgeRow kb = loadKnowledgeBase(tenant, kbId);
        String title = sanitizeFilename(filename);
        requireSupported(title);
        if (bytes == null || bytes.length == 0) {
            throw ForgeException.badRequest(ErrorCodes.EMPTY_DOCUMENT, "文档内容为空");
        }
        if (bytes.length > properties.maxUploadBytes()) {
            throw new ForgeException(ErrorCodes.FILE_TOO_LARGE, HttpStatus.PAYLOAD_TOO_LARGE,
                    "文件超过上限 " + (properties.maxUploadBytes() / 1024) + " KB");
        }
        String content = decode(bytes);
        if (content.isBlank()) {
            throw ForgeException.badRequest(ErrorCodes.EMPTY_DOCUMENT, "文档没有可解析的文本内容");
        }

        UUID documentId = Uuid7.generate();
        UUID jobId = Uuid7.generate();
        String checksum = Hashes.sha256Hex(content);
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO kb.document
                        (id, tenant_id, kb_id, source_type, source_uri, title, version, checksum,
                         status, acl, metadata, content)
                    VALUES (?, ?, ?, 'upload', ?, ?, 1, ?, 'pending', ?::jsonb, '{}'::jsonb, ?)
                    """, documentId, tenant.tenantId(), kbId, title, title, checksum,
                    "{\"visibility\":\"" + kb.visibility() + "\"}", content);
            insertJob(jdbc, jobId, tenant.tenantId(), kbId, documentId);
            return null;
        });

        try {
            ingest(tenant, kb, documentId, jobId, content);
            auditClient.record(actor, "document.upload", "document", documentId.toString(),
                    Map.of("kbId", kbId.toString(), "title", title, "bytes", bytes.length,
                            "status", "ready"));
        } catch (RuntimeException ex) {
            String message = failureMessage(ex);
            log.warn("文档摄取失败 documentId={} title={}", documentId, title, ex);
            markFailed(tenant, documentId, jobId, message);
            auditClient.record(actor, "document.upload", "document", documentId.toString(),
                    "error", ErrorCodes.INGESTION_FAILED,
                    Map.of("kbId", kbId.toString(), "title", title, "error", message));
        }
        return get(tenant, documentId.toString());
    }

    public DocumentView reindex(AuditActor actor, String documentIdValue) {
        RoleGuard.requireKnowledgeAdmin(actor.tenant());
        UUID documentId = KnowledgeBaseService.parseUuid(documentIdValue,
                ErrorCodes.DOCUMENT_NOT_FOUND, "文档不存在");
        TenantContext tenant = actor.tenant();
        ContentRow row = loadContentRow(tenant, documentId);
        if (row.content() == null || row.content().isBlank()) {
            throw new ForgeException(ErrorCodes.DOCUMENT_CONTENT_MISSING,
                    HttpStatus.CONFLICT, "该文档没有可重建索引的原文");
        }
        KnowledgeRow kb = loadKnowledgeBase(tenant, row.kbId());
        UUID jobId = Uuid7.generate();
        tenantJdbc.write(tenant, jdbc -> {
            insertJob(jdbc, jobId, tenant.tenantId(), row.kbId(), documentId);
            return null;
        });
        try {
            ingest(tenant, kb, documentId, jobId, row.content());
            auditClient.record(actor, "document.reindex", "document", documentId.toString(),
                    Map.of("kbId", row.kbId().toString(), "status", "ready"));
        } catch (RuntimeException ex) {
            String message = failureMessage(ex);
            log.warn("文档重建索引失败 documentId={}", documentId, ex);
            markFailed(tenant, documentId, jobId, message);
            auditClient.record(actor, "document.reindex", "document", documentId.toString(),
                    "error", ErrorCodes.INGESTION_FAILED, Map.of("error", message));
        }
        return get(tenant, documentId.toString());
    }

    public PageResponse<DocumentView> list(TenantContext tenant, String kbIdValue, int pageSize,
                                           String pageToken) {
        UUID kbId = KnowledgeBaseService.parseUuid(kbIdValue, ErrorCodes.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在");
        boolean includeRestricted = tenant.hasRole("tenant_owner") || tenant.hasRole("tenant_admin")
                || tenant.hasRole("agent_developer");
        int limit = Math.min(Math.max(pageSize, 1), 100);
        Cursor cursor = decodeCursor(pageToken);
        StringBuilder sql = new StringBuilder("""
                SELECT d.id, d.kb_id, d.title, d.source_type, d.source_uri, d.version, d.status,
                       d.chunk_count, d.token_count, d.error, d.created_at, d.updated_at,
                       COALESCE(length(d.content), 0) AS content_length
                  FROM kb.document d
                  JOIN kb.knowledge_base k ON k.id = d.kb_id AND k.tenant_id = d.tenant_id
                 WHERE d.tenant_id = ? AND d.kb_id = ? AND d.deleted_at IS NULL
                   AND (k.visibility = 'tenant' OR ?)
                """);
        List<Object> params = new ArrayList<>(List.of(tenant.tenantId(), kbId, includeRestricted));
        if (cursor != null) {
            sql.append(" AND (d.updated_at, d.id) < (?, ?::uuid)");
            params.add(OffsetDateTime.ofInstant(cursor.instant(), java.time.ZoneOffset.UTC));
            params.add(cursor.id());
        }
        sql.append(" ORDER BY d.updated_at DESC, d.id DESC LIMIT ?");
        params.add(limit);
        List<DocumentView> items = tenantJdbc.read(tenant,
                jdbc -> jdbc.query(sql.toString(), (rs, rowNum) -> toDocumentView(rs), params.toArray()));
        String nextToken = items.size() == limit ? encodeCursor(items.get(items.size() - 1)) : null;
        return PageResponse.of(items, nextToken);
    }

    public DocumentDetailView detail(TenantContext tenant, String documentIdValue) {
        UUID documentId = KnowledgeBaseService.parseUuid(documentIdValue,
                ErrorCodes.DOCUMENT_NOT_FOUND, "文档不存在");
        DocumentView document = get(tenant, documentIdValue);
        List<ChunkView> chunks = tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id, seq, content, token_count
                          FROM kb.document_chunk
                         WHERE tenant_id = ? AND document_id = ?
                         ORDER BY seq
                         LIMIT ?
                        """,
                        (rs, rowNum) -> new ChunkView(
                                rs.getString("id"),
                                rs.getInt("seq"),
                                rs.getString("content"),
                                rs.getInt("token_count")),
                        tenant.tenantId(), documentId, properties.chunkPreviewLimit()));
        return new DocumentDetailView(document, chunks);
    }

    public DocumentView get(TenantContext tenant, String documentIdValue) {
        UUID documentId = KnowledgeBaseService.parseUuid(documentIdValue,
                ErrorCodes.DOCUMENT_NOT_FOUND, "文档不存在");
        boolean includeRestricted = tenant.hasRole("tenant_owner") || tenant.hasRole("tenant_admin")
                || tenant.hasRole("agent_developer");
        List<DocumentView> views = tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT d.id, d.kb_id, d.title, d.source_type, d.source_uri, d.version, d.status,
                               d.chunk_count, d.token_count, d.error, d.created_at, d.updated_at,
                               COALESCE(length(d.content), 0) AS content_length
                          FROM kb.document d
                          JOIN kb.knowledge_base k ON k.id = d.kb_id AND k.tenant_id = d.tenant_id
                         WHERE d.id = ? AND d.tenant_id = ? AND d.deleted_at IS NULL
                           AND (k.visibility = 'tenant' OR ?)
                        """,
                        (rs, rowNum) -> toDocumentView(rs),
                        documentId, tenant.tenantId(), includeRestricted));
        if (views.isEmpty()) {
            throw ForgeException.notFound(ErrorCodes.DOCUMENT_NOT_FOUND, "文档不存在");
        }
        return views.get(0);
    }

    public void delete(AuditActor actor, String documentIdValue) {
        RoleGuard.requireKnowledgeAdmin(actor.tenant());
        UUID documentId = KnowledgeBaseService.parseUuid(documentIdValue,
                ErrorCodes.DOCUMENT_NOT_FOUND, "文档不存在");
        TenantContext tenant = actor.tenant();
        int updated = tenantJdbc.write(tenant, jdbc -> {
            int count = jdbc.update("""
                    UPDATE kb.document
                       SET status = 'offline', deleted_at = now(), updated_at = now(),
                           chunk_count = 0, token_count = 0
                     WHERE id = ? AND tenant_id = ? AND deleted_at IS NULL
                    """, documentId, tenant.tenantId());
            if (count > 0) {
                jdbc.update("DELETE FROM kb.document_chunk WHERE document_id = ? AND tenant_id = ?",
                        documentId, tenant.tenantId());
            }
            return count;
        });
        if (updated == 0) {
            throw ForgeException.notFound(ErrorCodes.DOCUMENT_NOT_FOUND, "文档不存在");
        }
        auditClient.record(actor, "document.delete", "document", documentId.toString(),
                Map.of("impact", "chunks_removed"));
    }

    public RetrievalResponse retrieve(TenantContext tenant, RetrieveRequest request) {
        int topK = request.topK() == null ? properties.defaultTopK()
                : Math.min(request.topK(), properties.maxTopK());
        UUID kbFilter = request.kbId() == null || request.kbId().isBlank()
                ? null : KnowledgeBaseService.parseUuid(request.kbId(),
                ErrorCodes.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在");
        boolean includeRestricted = tenant.hasRole("tenant_owner") || tenant.hasRole("tenant_admin")
                || tenant.hasRole("agent_developer");

        float[] queryVector = gatewayClient.embed(tenant, List.of(request.query())).get(0);
        String vector = toVectorLiteral(queryVector);
        StringBuilder sql = new StringBuilder("""
                SELECT c.id AS chunk_id, c.document_id, c.kb_id, c.seq, c.content,
                       d.title AS document_title, k.name AS kb_name,
                       1 - (c.embedding <=> ?::vector) AS score
                  FROM kb.document_chunk c
                  JOIN kb.document d ON d.id = c.document_id AND d.tenant_id = c.tenant_id
                  JOIN kb.knowledge_base k ON k.id = c.kb_id AND k.tenant_id = c.tenant_id
                 WHERE c.tenant_id = ?
                   AND c.embedding IS NOT NULL
                   AND d.status = 'ready' AND d.deleted_at IS NULL
                   AND k.status = 'active' AND k.deleted_at IS NULL
                   AND (k.visibility = 'tenant' OR ?)
                """);
        List<Object> params = new ArrayList<>();
        params.add(vector);
        params.add(tenant.tenantId());
        params.add(includeRestricted);
        if (kbFilter != null) {
            sql.append(" AND c.kb_id = ?");
            params.add(kbFilter);
        }
        sql.append(" ORDER BY c.embedding <=> ?::vector LIMIT ?");
        params.add(vector);
        params.add(topK);

        List<RetrievalHit> hits = tenantJdbc.read(tenant, jdbc -> {
            jdbc.execute("SET LOCAL hnsw.ef_search = 100");
            return jdbc.query(sql.toString(), (rs, rowNum) -> {
                double score = round(rs.getDouble("score"));
                return new RetrievalHit(rowNum + 1, rs.getString("chunk_id"),
                        rs.getString("document_id"), rs.getString("document_title"),
                        rs.getString("kb_id"), rs.getString("kb_name"), rs.getInt("seq"),
                        rs.getString("content"), score);
            }, params.toArray());
        });
        List<RetrievalHit> filtered = new ArrayList<>();
        for (RetrievalHit hit : hits) {
            if (hit.score() >= properties.minScore()) {
                filtered.add(new RetrievalHit(filtered.size() + 1, hit.chunkId(), hit.documentId(),
                        hit.documentTitle(), hit.kbId(), hit.kbName(), hit.seq(), hit.content(), hit.score()));
            }
        }
        double topScore = filtered.isEmpty() ? 0.0 : filtered.get(0).score();
        return new RetrievalResponse(request.query(), filtered, topScore);
    }

    private void ingest(TenantContext tenant, KnowledgeRow kb, UUID documentId, UUID jobId, String content) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE kb.document
                       SET status = 'parsing', error = NULL, updated_at = now()
                     WHERE id = ? AND tenant_id = ?
                    """, documentId, tenant.tenantId());
            jdbc.update("""
                    UPDATE kb.ingestion_job
                       SET status = 'running', started_at = now(), attempt = attempt + 1
                     WHERE id = ? AND tenant_id = ?
                    """, jobId, tenant.tenantId());
            return null;
        });

        List<String> chunks = TextChunker.chunk(content, properties.chunkSize(), properties.chunkOverlap());
        if (chunks.isEmpty()) {
            throw ForgeException.badRequest(ErrorCodes.EMPTY_DOCUMENT, "文档没有可解析的文本内容");
        }
        if (chunks.size() > TextChunker.MAX_CHUNKS) {
            throw new ForgeException(ErrorCodes.INGESTION_FAILED, HttpStatus.BAD_REQUEST,
                    "文档分块超过 " + TextChunker.MAX_CHUNKS + " 个，请拆分后上传");
        }
        List<float[]> vectors = embed(tenant, chunks);
        int totalTokens = chunks.stream().mapToInt(DocumentService::estimateTokens).sum();

        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("DELETE FROM kb.document_chunk WHERE document_id = ? AND tenant_id = ?",
                    documentId, tenant.tenantId());
            String acl = "{\"visibility\":\"" + kb.visibility() + "\"}";
            jdbc.batchUpdate("""
                    INSERT INTO kb.document_chunk
                        (id, tenant_id, kb_id, document_id, seq, content, token_count, acl, embedding, tsv)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::vector, to_tsvector('simple', ?))
                    """, new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int i) throws SQLException {
                    String chunk = chunks.get(i);
                    ps.setObject(1, Uuid7.generate());
                    ps.setObject(2, tenant.tenantId());
                    ps.setObject(3, kb.id());
                    ps.setObject(4, documentId);
                    ps.setInt(5, i);
                    ps.setString(6, chunk);
                    ps.setInt(7, estimateTokens(chunk));
                    ps.setString(8, acl);
                    ps.setString(9, toVectorLiteral(vectors.get(i)));
                    ps.setString(10, chunk);
                }

                @Override
                public int getBatchSize() {
                    return chunks.size();
                }
            });
            jdbc.update("""
                    UPDATE kb.document
                       SET status = 'ready', chunk_count = ?, token_count = ?, error = NULL,
                           updated_at = now()
                     WHERE id = ? AND tenant_id = ?
                    """, chunks.size(), totalTokens, documentId, tenant.tenantId());
            jdbc.update("""
                    UPDATE kb.ingestion_job
                       SET status = 'succeeded', chunk_count = ?, ended_at = now()
                     WHERE id = ? AND tenant_id = ?
                    """, chunks.size(), jobId, tenant.tenantId());
            return null;
        });
    }

    private List<float[]> embed(TenantContext tenant, List<String> chunks) {
        int batchSize = properties.embeddingBatchSize();
        List<float[]> vectors = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i += batchSize) {
            List<String> batch = chunks.subList(i, Math.min(chunks.size(), i + batchSize));
            vectors.addAll(gatewayClient.embed(tenant, batch));
        }
        return vectors;
    }

    private void markFailed(TenantContext tenant, UUID documentId, UUID jobId, String message) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE kb.document
                       SET status = 'failed', error = ?, chunk_count = 0, token_count = 0,
                           updated_at = now()
                     WHERE id = ? AND tenant_id = ?
                    """, truncate(message, 500), documentId, tenant.tenantId());
            jdbc.update("""
                    UPDATE kb.ingestion_job
                       SET status = 'failed', error = ?, ended_at = now()
                     WHERE id = ? AND tenant_id = ?
                    """, truncate(message, 500), jobId, tenant.tenantId());
            jdbc.update("DELETE FROM kb.document_chunk WHERE document_id = ? AND tenant_id = ?",
                    documentId, tenant.tenantId());
            return null;
        });
    }

    private KnowledgeRow loadKnowledgeBase(TenantContext tenant, UUID kbId) {
        List<KnowledgeRow> rows = tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id, name, visibility, status
                          FROM kb.knowledge_base
                         WHERE id = ? AND tenant_id = ? AND deleted_at IS NULL
                        """,
                        (rs, rowNum) -> new KnowledgeRow(
                                rs.getObject("id", UUID.class),
                                rs.getString("name"),
                                rs.getString("visibility"),
                                rs.getString("status")),
                        kbId, tenant.tenantId()));
        if (rows.isEmpty()) {
            throw ForgeException.notFound(ErrorCodes.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在");
        }
        KnowledgeRow row = rows.get(0);
        if (!"active".equals(row.status())) {
            throw ForgeException.notFound(ErrorCodes.KNOWLEDGE_BASE_NOT_FOUND, "知识库已停用");
        }
        return row;
    }

    private ContentRow loadContentRow(TenantContext tenant, UUID documentId) {
        List<ContentRow> rows = tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id, kb_id, content
                          FROM kb.document
                         WHERE id = ? AND tenant_id = ? AND deleted_at IS NULL
                        """,
                        (rs, rowNum) -> new ContentRow(
                                rs.getObject("id", UUID.class),
                                rs.getObject("kb_id", UUID.class),
                                rs.getString("content")),
                        documentId, tenant.tenantId()));
        if (rows.isEmpty()) {
            throw ForgeException.notFound(ErrorCodes.DOCUMENT_NOT_FOUND, "文档不存在");
        }
        return rows.get(0);
    }

    private void insertJob(org.springframework.jdbc.core.JdbcTemplate jdbc, UUID jobId, UUID tenantId,
                           UUID kbId, UUID documentId) {
        jdbc.update("""
                INSERT INTO kb.ingestion_job (id, tenant_id, kb_id, document_id, status)
                VALUES (?, ?, ?, ?, 'queued')
                """, jobId, tenantId, kbId, documentId);
    }

    private static String sanitizeFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return "未命名文档.txt";
        }
        String name = filename.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.strip();
        return name.length() > 200 ? name.substring(0, 200) : name;
    }

    private static void requireSupported(String filename) {
        String lower = filename.toLowerCase(Locale.ROOT);
        if (SUPPORTED_EXTENSIONS.stream().noneMatch(lower::endsWith)) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_FILE_TYPE,
                    "P1 仅支持 .txt 与 .md 文档");
        }
    }

    private static String decode(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        int probe = Math.min(text.length(), 2000);
        if (text.substring(0, probe).indexOf('\u0000') >= 0) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_FILE_TYPE, "文件疑似二进制，无法按文本解析");
        }
        return text;
    }

    private static String failureMessage(Throwable error) {
        if (error instanceof ForgeException forge) {
            return forge.getMessage();
        }
        return "解析或向量化失败，请检查文档内容后重试";
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static int estimateTokens(String text) {
        return Math.max(1, text.length() / 4);
    }

    static String toVectorLiteral(float[] vector) {
        StringBuilder builder = new StringBuilder(vector.length * 8).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(Float.toString(vector[i]));
        }
        return builder.append(']').toString();
    }

    private static double round(double value) {
        return Math.round(value * 10_000d) / 10_000d;
    }

    private String encodeCursor(DocumentView view) {
        if (view.updatedAt() == null) {
            return null;
        }
        String raw = view.updatedAt() + "|" + view.id();
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private Cursor decodeCursor(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            int separator = raw.lastIndexOf('|');
            OffsetDateTime updatedAt = OffsetDateTime.parse(raw.substring(0, separator));
            UUID id = UUID.fromString(raw.substring(separator + 1));
            return new Cursor(updatedAt.toInstant(), id);
        } catch (RuntimeException ex) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_PAGE_TOKEN, "pageToken 不合法");
        }
    }

    private static DocumentView toDocumentView(ResultSet rs) throws SQLException {
        return new DocumentView(
                rs.getString("id"),
                rs.getString("kb_id"),
                rs.getString("title"),
                rs.getString("source_type"),
                rs.getString("source_uri"),
                rs.getInt("version"),
                rs.getString("status"),
                rs.getInt("chunk_count"),
                rs.getInt("token_count"),
                rs.getLong("content_length"),
                rs.getString("error"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private record KnowledgeRow(UUID id, String name, String visibility, String status) {
    }

    private record ContentRow(UUID id, UUID kbId, String content) {
    }

    private record Cursor(Instant instant, UUID id) {
    }
}

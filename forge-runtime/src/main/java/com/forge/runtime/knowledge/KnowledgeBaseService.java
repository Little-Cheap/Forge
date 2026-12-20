package com.forge.runtime.knowledge;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.audit.AuditClient;
import com.forge.runtime.db.TenantJdbc;
import com.forge.runtime.security.RoleGuard;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 知识库 CRUD。可见范围在查询阶段过滤，避免标题泄露。 */
@Service
public class KnowledgeBaseService {

    private final TenantJdbc tenantJdbc;
    private final AuditClient auditClient;

    public KnowledgeBaseService(TenantJdbc tenantJdbc, AuditClient auditClient) {
        this.tenantJdbc = tenantJdbc;
        this.auditClient = auditClient;
    }

    public List<KnowledgeBaseView> list(TenantContext tenant) {
        boolean includeRestricted = isAdmin(tenant);
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT k.id, k.key, k.name, k.description, k.visibility, k.status,
                               k.created_at, k.updated_at,
                               COALESCE(d.doc_count, 0) AS doc_count,
                               COALESCE(d.chunk_count, 0) AS chunk_count
                          FROM kb.knowledge_base k
                          LEFT JOIN (
                                SELECT kb_id,
                                       count(*) FILTER (WHERE deleted_at IS NULL) AS doc_count,
                                       COALESCE(sum(chunk_count) FILTER (WHERE deleted_at IS NULL), 0) AS chunk_count
                                  FROM kb.document
                                 WHERE tenant_id = ?
                                 GROUP BY kb_id
                          ) d ON d.kb_id = k.id
                         WHERE k.tenant_id = ?
                           AND k.deleted_at IS NULL
                           AND (k.visibility = 'tenant' OR ?)
                         ORDER BY k.updated_at DESC
                        """,
                        (rs, rowNum) -> toView(rs),
                        tenant.tenantId(), tenant.tenantId(), includeRestricted));
    }

    public KnowledgeBaseView get(TenantContext tenant, String id) {
        UUID kbId = parseUuid(id, ErrorCodes.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在");
        boolean includeRestricted = isAdmin(tenant);
        List<KnowledgeBaseView> views = tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT k.id, k.key, k.name, k.description, k.visibility, k.status,
                               k.created_at, k.updated_at,
                               COALESCE(d.doc_count, 0) AS doc_count,
                               COALESCE(d.chunk_count, 0) AS chunk_count
                          FROM kb.knowledge_base k
                          LEFT JOIN (
                                SELECT kb_id,
                                       count(*) FILTER (WHERE deleted_at IS NULL) AS doc_count,
                                       COALESCE(sum(chunk_count) FILTER (WHERE deleted_at IS NULL), 0) AS chunk_count
                                  FROM kb.document
                                 WHERE tenant_id = ?
                                 GROUP BY kb_id
                          ) d ON d.kb_id = k.id
                         WHERE k.id = ? AND k.tenant_id = ? AND k.deleted_at IS NULL
                           AND (k.visibility = 'tenant' OR ?)
                        """,
                        (rs, rowNum) -> toView(rs),
                        tenant.tenantId(), kbId, tenant.tenantId(), includeRestricted));
        if (views.isEmpty()) {
            throw ForgeException.notFound(ErrorCodes.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在");
        }
        return views.get(0);
    }

    public KnowledgeBaseView create(AuditActor actor, CreateKnowledgeBaseRequest request) {
        RoleGuard.requireKnowledgeAdmin(actor.tenant());
        String visibility = request.visibility() == null ? "tenant" : request.visibility();
        String key = request.key() == null || request.key().isBlank()
                ? generateKey(request.name()) : request.key().trim();
        UUID id = Uuid7.generate();
        TenantContext tenant = actor.tenant();

        Long duplicate = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject("""
                SELECT count(*) FROM kb.knowledge_base
                 WHERE tenant_id = ? AND key = ? AND deleted_at IS NULL
                """, Long.class, tenant.tenantId(), key));
        if (duplicate != null && duplicate > 0) {
            throw new ForgeException(ErrorCodes.KNOWLEDGE_BASE_KEY_EXISTS,
                    org.springframework.http.HttpStatus.CONFLICT, "知识库标识已存在：" + key);
        }

        try {
            tenantJdbc.write(tenant, jdbc -> jdbc.update("""
                    INSERT INTO kb.knowledge_base
                        (id, tenant_id, key, name, description, embedding_model, chunk_config,
                         acl_default, visibility, status)
                    VALUES (?, ?, ?, ?, ?, 'forge-embedding', '{}'::jsonb, '{}'::jsonb, ?, 'active')
                    """, id, tenant.tenantId(), key, request.name().trim(), emptyToNull(request.description()),
                    visibility));
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ForgeException(ErrorCodes.KNOWLEDGE_BASE_KEY_EXISTS,
                    org.springframework.http.HttpStatus.CONFLICT, "知识库标识已存在：" + key);
        }

        auditClient.record(actor, "knowledge.base.create", "knowledge_base", id.toString(),
                Map.of("key", key, "visibility", visibility));
        return get(tenant, id.toString());
    }

    public void delete(AuditActor actor, String id) {
        RoleGuard.requireKnowledgeAdmin(actor.tenant());
        UUID kbId = parseUuid(id, ErrorCodes.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在");
        TenantContext tenant = actor.tenant();
        int updated = tenantJdbc.write(tenant, jdbc -> {
            int count = jdbc.update("""
                    UPDATE kb.knowledge_base
                       SET status = 'disabled', deleted_at = now(), updated_at = now()
                     WHERE id = ? AND tenant_id = ? AND deleted_at IS NULL
                    """, kbId, tenant.tenantId());
            if (count > 0) {
                jdbc.update("""
                        UPDATE kb.document
                           SET status = 'offline', deleted_at = now(), updated_at = now()
                         WHERE kb_id = ? AND tenant_id = ? AND deleted_at IS NULL
                        """, kbId, tenant.tenantId());
                jdbc.update("DELETE FROM kb.document_chunk WHERE kb_id = ? AND tenant_id = ?",
                        kbId, tenant.tenantId());
            }
            return count;
        });
        if (updated == 0) {
            throw ForgeException.notFound(ErrorCodes.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在");
        }
        auditClient.record(actor, "knowledge.base.delete", "knowledge_base", kbId.toString(),
                Map.of("impact", "documents_offline"));
    }

    boolean isAdmin(TenantContext tenant) {
        return tenant.hasRole("tenant_owner") || tenant.hasRole("tenant_admin")
                || tenant.hasRole("agent_developer");
    }

    static UUID parseUuid(String value, String code, String message) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException ex) {
            throw ForgeException.notFound(code, message);
        }
    }

    private static String generateKey(String name) {
        String slug = name == null ? "" : name.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.length() < 2) {
            slug = "kb";
        }
        if (slug.length() > 28) {
            slug = slug.substring(0, 28);
        }
        return slug + "-" + UUID.randomUUID().toString().substring(0, 6);
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static KnowledgeBaseView toView(ResultSet rs) throws SQLException {
        return new KnowledgeBaseView(
                rs.getString("id"),
                rs.getString("key"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("visibility"),
                rs.getString("status"),
                rs.getLong("doc_count"),
                rs.getLong("chunk_count"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }
}

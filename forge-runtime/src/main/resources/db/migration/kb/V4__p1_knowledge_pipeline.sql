-- P1 知识库：可见范围、软删、原文留存与解析统计。
-- 说明：P1 暂以 DB 文本列保存原文以便重建索引，对象存储接入后迁到 MinIO（见 README 偏差）。

SET TIME ZONE 'UTC';

ALTER TABLE kb.knowledge_base
    ADD COLUMN visibility text NOT NULL DEFAULT 'tenant'
        CHECK (visibility IN ('tenant','admins')),
    ADD COLUMN deleted_at timestamptz;

ALTER TABLE kb.document
    ADD COLUMN content text,
    ADD COLUMN chunk_count int NOT NULL DEFAULT 0,
    ADD COLUMN token_count int NOT NULL DEFAULT 0,
    ADD COLUMN error text,
    ADD COLUMN deleted_at timestamptz;

CREATE INDEX ix_document_active
    ON kb.document(tenant_id, kb_id, updated_at DESC)
    WHERE deleted_at IS NULL;

ALTER TABLE kb.ingestion_job
    ADD COLUMN chunk_count int NOT NULL DEFAULT 0;

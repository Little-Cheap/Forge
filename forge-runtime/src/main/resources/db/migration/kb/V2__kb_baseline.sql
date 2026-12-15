-- 知识库基线：知识库、文档、分块、摄取任务。见 docs/architecture/08-data-model-api.md 第 4.3、5.6 节。

SET TIME ZONE 'UTC';

CREATE TABLE kb.knowledge_base (
    id               uuid PRIMARY KEY,
    tenant_id        uuid NOT NULL,
    key              text NOT NULL,
    name             text NOT NULL,
    description      text,
    embedding_model  text NOT NULL DEFAULT 'bge-m3',
    chunk_config     jsonb NOT NULL DEFAULT '{}'::jsonb,
    acl_default      jsonb NOT NULL DEFAULT '{}'::jsonb,
    status           text NOT NULL DEFAULT 'active' CHECK (status IN ('active','disabled')),
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, key)
);

CREATE TABLE kb.document (
    id           uuid PRIMARY KEY,
    tenant_id    uuid NOT NULL,
    kb_id        uuid NOT NULL REFERENCES kb.knowledge_base(id) ON DELETE CASCADE,
    source_type  text NOT NULL CHECK (source_type IN ('upload','url','feishu_doc','faq')),
    source_uri   text,
    title        text NOT NULL,
    version      int NOT NULL DEFAULT 1,
    checksum     text,
    status       text NOT NULL DEFAULT 'pending'
                 CHECK (status IN ('pending','parsing','ready','partial_failed','failed','offline')),
    acl          jsonb NOT NULL DEFAULT '{}'::jsonb,
    metadata     jsonb NOT NULL DEFAULT '{}'::jsonb,
    effective_at timestamptz,
    expire_at    timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_document_kb ON kb.document(tenant_id, kb_id, updated_at DESC);

CREATE TABLE kb.document_chunk (
    id           uuid PRIMARY KEY,
    tenant_id    uuid NOT NULL,
    kb_id        uuid NOT NULL,
    document_id  uuid NOT NULL,
    seq          int NOT NULL,
    content      text NOT NULL,
    token_count  int NOT NULL DEFAULT 0,
    acl          jsonb NOT NULL DEFAULT '{}'::jsonb,
    embedding    vector(1024),
    tsv          tsvector,
    created_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (document_id, seq)
);
CREATE INDEX ix_chunk_kb ON kb.document_chunk(tenant_id, kb_id);
CREATE INDEX ix_chunk_tsv ON kb.document_chunk USING gin(tsv);
CREATE INDEX ix_chunk_vec ON kb.document_chunk
    USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64);

CREATE TABLE kb.ingestion_job (
    id           uuid PRIMARY KEY,
    tenant_id    uuid NOT NULL,
    kb_id        uuid NOT NULL,
    document_id  uuid NOT NULL,
    status       text NOT NULL DEFAULT 'queued'
                 CHECK (status IN ('queued','running','succeeded','failed','canceled')),
    error        text,
    attempt      int NOT NULL DEFAULT 0,
    started_at   timestamptz,
    ended_at     timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_ingestion_job_status ON kb.ingestion_job(tenant_id, status, created_at);

DO $$
DECLARE
    target record;
BEGIN
    FOR target IN
        SELECT c.table_name
          FROM information_schema.columns c
          JOIN information_schema.tables t
            ON t.table_schema = c.table_schema
           AND t.table_name = c.table_name
           AND t.table_type = 'BASE TABLE'
         WHERE c.table_schema = 'kb'
           AND c.column_name = 'tenant_id'
    LOOP
        EXECUTE format('ALTER TABLE kb.%I ENABLE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('ALTER TABLE kb.%I FORCE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON kb.%I', target.table_name);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON kb.%I USING (tenant_id = current_setting(''forge.tenant_id'', true)::uuid) WITH CHECK (tenant_id = current_setting(''forge.tenant_id'', true)::uuid)',
            target.table_name);
    END LOOP;
END
$$;

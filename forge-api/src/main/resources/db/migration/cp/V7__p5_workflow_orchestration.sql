-- P5 跨系统编排控制面：流程定义、不可变版本与触发器配置。
-- 所有业务表强制 RLS；Webhook 密钥只存 AES-GCM 密文与掩码，不返回明文。
SET TIME ZONE 'UTC';

CREATE TABLE cp.workflow (
    id                    uuid PRIMARY KEY,
    tenant_id             uuid NOT NULL REFERENCES cp.tenant(id),
    key                   text NOT NULL,
    name                  text NOT NULL,
    description           text,
    status                text NOT NULL DEFAULT 'active' CHECK (status IN ('active','archived')),
    current_version_id    uuid,
    published_version_id  uuid,
    created_by            uuid,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, key)
);

CREATE TABLE cp.workflow_version (
    id            uuid PRIMARY KEY,
    tenant_id     uuid NOT NULL REFERENCES cp.tenant(id),
    workflow_id   uuid NOT NULL REFERENCES cp.workflow(id) ON DELETE CASCADE,
    version       int NOT NULL CHECK (version >= 1),
    status        text NOT NULL DEFAULT 'draft' CHECK (status IN ('draft','published','deprecated')),
    spec          jsonb NOT NULL DEFAULT '{}'::jsonb,
    spec_digest   text,
    changelog     text,
    created_by    uuid,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    published_at  timestamptz,
    UNIQUE (workflow_id, version)
);
CREATE INDEX ix_workflow_version_workflow ON cp.workflow_version(workflow_id, version DESC);

CREATE TABLE cp.workflow_trigger (
    id                 uuid PRIMARY KEY,
    tenant_id          uuid NOT NULL REFERENCES cp.tenant(id),
    workflow_id        uuid NOT NULL REFERENCES cp.workflow(id) ON DELETE CASCADE,
    version_id         uuid NOT NULL REFERENCES cp.workflow_version(id) ON DELETE CASCADE,
    trigger_key        text NOT NULL,
    type               text NOT NULL CHECK (type IN ('manual','webhook','schedule','channel')),
    config             jsonb NOT NULL DEFAULT '{}'::jsonb,
    secret_ciphertext  bytea,
    secret_masked      text,
    secret_fingerprint text,
    enabled            boolean NOT NULL DEFAULT true,
    next_run_at        timestamptz,
    last_run_at        timestamptz,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    UNIQUE (version_id, trigger_key)
);
CREATE INDEX ix_workflow_trigger_due
    ON cp.workflow_trigger(tenant_id, type, next_run_at)
    WHERE type = 'schedule' AND enabled;

-- 发布后版本不可变：即使服务层误操作，也不允许修改已发布/已废弃版本的 spec 或版本号。
CREATE OR REPLACE FUNCTION cp.workflow_version_immutable() RETURNS trigger AS $$
BEGIN
    IF OLD.status IN ('published','deprecated')
       AND (NEW.spec IS DISTINCT FROM OLD.spec
            OR NEW.version IS DISTINCT FROM OLD.version
            OR NEW.workflow_id IS DISTINCT FROM OLD.workflow_id) THEN
        RAISE EXCEPTION 'published workflow version is immutable';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_workflow_version_immutable
    BEFORE UPDATE ON cp.workflow_version
    FOR EACH ROW EXECUTE FUNCTION cp.workflow_version_immutable();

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
         WHERE c.table_schema = 'cp'
           AND c.table_name IN ('workflow', 'workflow_version', 'workflow_trigger')
           AND c.column_name = 'tenant_id'
    LOOP
        EXECUTE format('ALTER TABLE cp.%I ENABLE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('ALTER TABLE cp.%I FORCE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON cp.%I', target.table_name);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON cp.%I USING (tenant_id = current_setting(''forge.tenant_id'', true)::uuid) WITH CHECK (tenant_id = current_setting(''forge.tenant_id'', true)::uuid)',
            target.table_name);
    END LOOP;
END
$$;

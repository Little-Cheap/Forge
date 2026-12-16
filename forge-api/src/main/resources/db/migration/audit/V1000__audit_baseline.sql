-- 审计基线：哈希链审计日志与链头。见 docs/architecture/02-tenancy-iam-audit.md 第 5.2 节。
-- 应用角色不允许 UPDATE/DELETE 审计日志，只允许追加。

SET TIME ZONE 'UTC';

CREATE TABLE audit.audit_log (
    id              uuid NOT NULL,
    tenant_id       uuid NOT NULL,
    seq             bigint NOT NULL,
    occurred_at     timestamptz NOT NULL,
    actor_type      text NOT NULL,
    actor_id        text NOT NULL,
    actor_name      text,
    on_behalf_of    text,
    action          text NOT NULL,
    resource_type   text NOT NULL,
    resource_id     text,
    result          text NOT NULL,
    reason          text,
    ip              inet,
    user_agent      text,
    request_id      text,
    trace_id        text,
    before_digest   text,
    after_digest    text,
    detail          jsonb NOT NULL DEFAULT '{}'::jsonb,
    prev_hash       text NOT NULL,
    hash            text NOT NULL,
    PRIMARY KEY (id, occurred_at),
    UNIQUE (tenant_id, occurred_at, seq)
) PARTITION BY RANGE (occurred_at);

CREATE TABLE audit.audit_log_2026_12 PARTITION OF audit.audit_log
    FOR VALUES FROM ('2026-12-01 00:00:00+00') TO ('2027-01-01 00:00:00+00');
CREATE TABLE audit.audit_log_2027_01 PARTITION OF audit.audit_log
    FOR VALUES FROM ('2027-01-01 00:00:00+00') TO ('2027-02-01 00:00:00+00');
CREATE TABLE audit.audit_log_2027_02 PARTITION OF audit.audit_log
    FOR VALUES FROM ('2027-02-01 00:00:00+00') TO ('2027-03-01 00:00:00+00');

CREATE INDEX ix_audit_log_tenant_time ON audit.audit_log(tenant_id, occurred_at DESC);
CREATE INDEX ix_audit_log_tenant_action ON audit.audit_log(tenant_id, action, occurred_at DESC);
CREATE INDEX ix_audit_log_tenant_actor ON audit.audit_log(tenant_id, actor_id, occurred_at DESC);
CREATE INDEX ix_audit_log_occurred_brin ON audit.audit_log USING brin(occurred_at);

CREATE TABLE audit.chain_head (
    tenant_id   uuid PRIMARY KEY,
    last_seq    bigint NOT NULL DEFAULT 0,
    last_hash   text NOT NULL DEFAULT '',
    updated_at  timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE audit.audit_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE audit.audit_log FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON audit.audit_log
    USING (tenant_id = current_setting('forge.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('forge.tenant_id', true)::uuid);

-- 分区表需单独启用 RLS，避免绕过父表直接查询分区。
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
         WHERE c.table_schema = 'audit'
           AND c.column_name = 'tenant_id'
    LOOP
        EXECUTE format('ALTER TABLE audit.%I ENABLE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('ALTER TABLE audit.%I FORCE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON audit.%I', target.table_name);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON audit.%I USING (tenant_id = current_setting(''forge.tenant_id'', true)::uuid) WITH CHECK (tenant_id = current_setting(''forge.tenant_id'', true)::uuid)',
            target.table_name);
    END LOOP;
END
$$;

-- 审计只追加：撤销当前应用角色对审计日志的修改与删除权限。
REVOKE UPDATE, DELETE ON audit.audit_log FROM CURRENT_USER;

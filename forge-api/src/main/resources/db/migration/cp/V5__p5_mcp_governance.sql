-- P5 MCP 工具注册与调用治理：连接器鉴权配置、工具快照告警、策略主体扩展、凭据短期租约。
-- 基线表结构见 08 文档 5.3 节；本迁移只做 expand，不删除既有列。
SET TIME ZONE 'UTC';

ALTER TABLE cp.mcp_server
    ADD COLUMN IF NOT EXISTS auth_config jsonb NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN IF NOT EXISTS last_tested_at timestamptz,
    ADD COLUMN IF NOT EXISTS last_error text,
    ADD COLUMN IF NOT EXISTS updated_by uuid;

ALTER TABLE cp.mcp_tool
    ADD COLUMN IF NOT EXISTS schema_warnings jsonb NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN IF NOT EXISTS last_discovered_at timestamptz NOT NULL DEFAULT now();

-- P0 只允许租户/用户/角色/Agent；P5 增加团队主体，用于团队级工具覆盖策略。
DO $$
DECLARE
    constraint_name text;
BEGIN
    SELECT conname INTO constraint_name
      FROM pg_constraint
     WHERE conrelid = 'cp.tool_policy'::regclass
       AND contype = 'c'
       AND pg_get_constraintdef(oid) LIKE '%subject_type%';
    IF constraint_name IS NOT NULL THEN
        EXECUTE format('ALTER TABLE cp.tool_policy DROP CONSTRAINT %I', constraint_name);
    END IF;
    ALTER TABLE cp.tool_policy
        ADD CONSTRAINT tool_policy_subject_type_check
        CHECK (subject_type IN ('tenant','team','user','role','agent'));
END
$$;

CREATE UNIQUE INDEX IF NOT EXISTS ux_tool_policy_subject_tool
    ON cp.tool_policy(tenant_id, subject_type, subject_id, tool_ref);

-- 短期凭据租约：一次性、绑定 Run 与工具，明文只在签发响应中出现一次。
CREATE TABLE IF NOT EXISTS cp.credential_lease (
    id            uuid PRIMARY KEY,
    tenant_id     uuid NOT NULL REFERENCES cp.tenant(id),
    credential_id uuid NOT NULL REFERENCES cp.credential(id),
    run_id        uuid,
    tool_ref      text,
    purpose       text NOT NULL,
    expires_at    timestamptz NOT NULL,
    used_at       timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_credential_lease_tenant
    ON cp.credential_lease(tenant_id, expires_at DESC);

-- 新表与既有表统一复核失败关闭的 RLS。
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
           AND c.table_name IN ('mcp_server', 'mcp_tool', 'tool_policy', 'credential', 'credential_lease')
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

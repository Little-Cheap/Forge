-- P4 多智能体团队协作：在既有 cp.agent / cp.agent_version / cp.team / cp.team_member 上补齐字段。
-- 基线表结构见 08 文档 4.1 节；P4 只追加模板来源与 pipeline 阶段顺序，不改既有语义。
SET TIME ZONE 'UTC';

ALTER TABLE cp.agent ADD COLUMN IF NOT EXISTS template_key text;
CREATE INDEX IF NOT EXISTS ix_agent_tenant_status ON cp.agent(tenant_id, status, updated_at DESC);

ALTER TABLE cp.team_member ADD COLUMN IF NOT EXISTS member_order int NOT NULL DEFAULT 0;
CREATE INDEX IF NOT EXISTS ix_team_member_order ON cp.team_member(team_id, member_order);

-- 团队定义包含协调者与限额，P4 约定为 spec JSONB；为运行时快速读取已发布成员补索引。
CREATE INDEX IF NOT EXISTS ix_agent_version_published
    ON cp.agent_version(tenant_id, agent_id, version DESC) WHERE status = 'published';

-- 复核四张表的 RLS：迁移在既有库上升级时保持失败关闭。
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
           AND c.table_name IN ('agent', 'agent_version', 'team', 'team_member')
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

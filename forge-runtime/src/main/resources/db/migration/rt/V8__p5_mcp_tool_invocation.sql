-- P5 MCP 工具调用治理：审批上下文、工具调用审计明细与 tool step 类型。
SET TIME ZONE 'UTC';

ALTER TABLE rt.approval
    ADD COLUMN IF NOT EXISTS server_key text,
    ADD COLUMN IF NOT EXISTS tool_name text,
    ADD COLUMN IF NOT EXISTS agent_id uuid,
    ADD COLUMN IF NOT EXISTS team_id uuid,
    ADD COLUMN IF NOT EXISTS constraints jsonb NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN IF NOT EXISTS requested_at timestamptz NOT NULL DEFAULT now();

ALTER TABLE rt.tool_invocation
    ADD COLUMN IF NOT EXISTS server_key text,
    ADD COLUMN IF NOT EXISTS tool_name text,
    ADD COLUMN IF NOT EXISTS decision text,
    ADD COLUMN IF NOT EXISTS approval_id uuid,
    ADD COLUMN IF NOT EXISTS args_preview jsonb NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN IF NOT EXISTS result_preview text,
    ADD COLUMN IF NOT EXISTS result_bytes int,
    ADD COLUMN IF NOT EXISTS retry_count int NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS error_message text,
    ADD COLUMN IF NOT EXISTS requested_by uuid,
    ADD COLUMN IF NOT EXISTS finished_at timestamptz;

CREATE INDEX IF NOT EXISTS ix_tool_invocation_tenant_time
    ON rt.tool_invocation(tenant_id, created_at DESC);
CREATE INDEX IF NOT EXISTS ix_tool_invocation_status
    ON rt.tool_invocation(tenant_id, status, created_at DESC);

-- rt.run_step.type 增加 tool；旧约束名由 PostgreSQL 自动生成，先按定义查找再替换。
DO $$
DECLARE
    constraint_name text;
BEGIN
    SELECT conname INTO constraint_name
      FROM pg_constraint
     WHERE conrelid = 'rt.run_step'::regclass
       AND contype = 'c'
       AND pg_get_constraintdef(oid) LIKE '%type%';
    IF constraint_name IS NOT NULL THEN
        EXECUTE format('ALTER TABLE rt.run_step DROP CONSTRAINT %I', constraint_name);
    END IF;
    ALTER TABLE rt.run_step
        ADD CONSTRAINT run_step_type_check
        CHECK (type IN ('plan','model','knowledge','delegation','synthesis','tool'));
END
$$;

-- 复核 RLS：审批与工具调用必须始终按租户隔离。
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
         WHERE c.table_schema = 'rt'
           AND c.table_name IN ('approval', 'approval_decision', 'tool_invocation', 'run_step')
           AND c.column_name = 'tenant_id'
    LOOP
        EXECUTE format('ALTER TABLE rt.%I ENABLE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('ALTER TABLE rt.%I FORCE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON rt.%I', target.table_name);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON rt.%I USING (tenant_id = current_setting(''forge.tenant_id'', true)::uuid) WITH CHECK (tenant_id = current_setting(''forge.tenant_id'', true)::uuid)',
            target.table_name);
    END LOOP;
END
$$;

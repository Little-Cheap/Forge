-- P5 跨系统编排运行时：工作流 Run / Turn / Step / Checkpoint 与审批扩展。
-- 工作流运行同样强制 RLS；事件复用 rt.run_event（run_id 无外键），
-- 工具调用复用 rt.tool_invocation（step_key 带节点与尝试号），审批复用 rt.approval。
SET TIME ZONE 'UTC';

CREATE TABLE rt.workflow_run (
    id                  uuid PRIMARY KEY,
    tenant_id           uuid NOT NULL,
    workflow_id         uuid NOT NULL,
    workflow_version_id uuid NOT NULL,
    workflow_key        text NOT NULL,
    workflow_name       text,
    workflow_version    int NOT NULL,
    status              text NOT NULL DEFAULT 'queued'
                        CHECK (status IN ('queued','running','waiting_approval','succeeded','failed','canceled','expired')),
    trigger_type        text NOT NULL
                        CHECK (trigger_type IN ('manual','webhook','schedule','channel')),
    trigger_key         text NOT NULL DEFAULT '',
    idempotency_key     text,
    input               jsonb NOT NULL DEFAULT '{}'::jsonb,
    output              jsonb NOT NULL DEFAULT '{}'::jsonb,
    definition          jsonb NOT NULL DEFAULT '{}'::jsonb,
    error_code          text,
    error_message       text,
    current_step_id     text,
    attempt             int NOT NULL DEFAULT 0,
    max_attempts        int NOT NULL DEFAULT 3,
    cancel_requested    boolean NOT NULL DEFAULT false,
    state_version       bigint NOT NULL DEFAULT 0,
    requested_by        uuid,
    created_at          timestamptz NOT NULL DEFAULT now(),
    started_at          timestamptz,
    ended_at            timestamptz
);
CREATE UNIQUE INDEX ux_workflow_run_idempotency
    ON rt.workflow_run(tenant_id, workflow_id, trigger_key, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
CREATE INDEX ix_workflow_run_tenant_created ON rt.workflow_run(tenant_id, created_at DESC);
CREATE INDEX ix_workflow_run_workflow ON rt.workflow_run(tenant_id, workflow_id, created_at DESC);

CREATE TABLE rt.workflow_turn (
    id          uuid PRIMARY KEY,
    tenant_id   uuid NOT NULL,
    run_id      uuid NOT NULL REFERENCES rt.workflow_run(id) ON DELETE CASCADE,
    seq         int NOT NULL,
    node_id     text NOT NULL,
    node_type   text NOT NULL,
    status      text NOT NULL DEFAULT 'running'
                CHECK (status IN ('running','waiting_approval','succeeded','failed','skipped','canceled')),
    input       jsonb NOT NULL DEFAULT '{}'::jsonb,
    output      jsonb NOT NULL DEFAULT '{}'::jsonb,
    error       text,
    started_at  timestamptz NOT NULL DEFAULT now(),
    ended_at    timestamptz,
    UNIQUE (run_id, seq)
);
CREATE INDEX ix_workflow_turn_run ON rt.workflow_turn(run_id, seq);

CREATE TABLE rt.workflow_step (
    id          uuid PRIMARY KEY,
    tenant_id   uuid NOT NULL,
    run_id      uuid NOT NULL REFERENCES rt.workflow_run(id) ON DELETE CASCADE,
    turn_id     uuid NOT NULL REFERENCES rt.workflow_turn(id) ON DELETE CASCADE,
    turn_seq    int NOT NULL,
    seq         int NOT NULL,
    step_key    text NOT NULL,
    node_id     text NOT NULL,
    type        text NOT NULL
                CHECK (type IN ('mcp_tool','agent','team','approval','condition','wait','compensation')),
    status      text NOT NULL DEFAULT 'running'
                CHECK (status IN ('running','waiting_approval','succeeded','failed','skipped','canceled')),
    attempt     int NOT NULL DEFAULT 1,
    input       jsonb NOT NULL DEFAULT '{}'::jsonb,
    output      jsonb NOT NULL DEFAULT '{}'::jsonb,
    error       text,
    latency_ms  int,
    started_at  timestamptz NOT NULL DEFAULT now(),
    ended_at    timestamptz,
    UNIQUE (run_id, step_key)
);
CREATE INDEX ix_workflow_step_run ON rt.workflow_step(run_id, turn_seq, seq);

CREATE TABLE rt.workflow_checkpoint (
    id             uuid PRIMARY KEY,
    tenant_id      uuid NOT NULL,
    run_id         uuid NOT NULL REFERENCES rt.workflow_run(id) ON DELETE CASCADE,
    seq            bigint NOT NULL,
    state          jsonb NOT NULL DEFAULT '{}'::jsonb,
    state_version  bigint NOT NULL DEFAULT 0,
    created_at     timestamptz NOT NULL DEFAULT now(),
    UNIQUE (run_id, seq)
);

-- 审批来源：run=Agent/Team 运行内工具调用；workflow=工作流人工审批节点或工作流内工具调用。
ALTER TABLE rt.approval ADD COLUMN IF NOT EXISTS target_type text NOT NULL DEFAULT 'run';
ALTER TABLE rt.approval DROP CONSTRAINT IF EXISTS approval_target_type_check;
ALTER TABLE rt.approval ADD CONSTRAINT approval_target_type_check CHECK (target_type IN ('run','workflow'));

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
           AND c.table_name IN ('workflow_run', 'workflow_turn', 'workflow_step', 'workflow_checkpoint')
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

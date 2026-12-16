-- P4 多智能体运行编排：Run 扩展字段、Turn / Step 明细表与检查点续跑支撑。
-- Run 仍以 rt.run 为恢复、计量与审计单位；Turn/Step 只记录可追踪的执行事实。
SET TIME ZONE 'UTC';

ALTER TABLE rt.run
    ADD COLUMN IF NOT EXISTS agent_id uuid,
    ADD COLUMN IF NOT EXISTS mode text NOT NULL DEFAULT 'solo'
        CHECK (mode IN ('solo','supervisor','pipeline')),
    ADD COLUMN IF NOT EXISTS input jsonb NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN IF NOT EXISTS output jsonb NOT NULL DEFAULT '{}'::jsonb,
    -- 创建 Run 时冻结的 Agent/Team 定义快照，续跑不跟随最新版本。
    ADD COLUMN IF NOT EXISTS definition jsonb NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN IF NOT EXISTS mock boolean NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS total_tokens bigint NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS cancel_requested boolean NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS max_attempts int NOT NULL DEFAULT 3;

CREATE INDEX IF NOT EXISTS ix_run_created ON rt.run(tenant_id, created_at DESC);
CREATE INDEX IF NOT EXISTS ix_run_team ON rt.run(tenant_id, team_id, created_at DESC);

CREATE TABLE IF NOT EXISTS rt.run_turn (
    id          uuid PRIMARY KEY,
    tenant_id   uuid NOT NULL,
    run_id      uuid NOT NULL REFERENCES rt.run(id) ON DELETE CASCADE,
    seq         int NOT NULL,
    status      text NOT NULL DEFAULT 'running'
                CHECK (status IN ('running','succeeded','failed','canceled')),
    agent_id    uuid,
    agent_name  text,
    input       text,
    output      text,
    error       text,
    started_at  timestamptz NOT NULL DEFAULT now(),
    ended_at    timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (run_id, seq)
);
CREATE INDEX IF NOT EXISTS ix_run_turn_run ON rt.run_turn(tenant_id, run_id, seq);

CREATE TABLE IF NOT EXISTS rt.run_step (
    id          uuid PRIMARY KEY,
    tenant_id   uuid NOT NULL,
    run_id      uuid NOT NULL REFERENCES rt.run(id) ON DELETE CASCADE,
    turn_id     uuid NOT NULL REFERENCES rt.run_turn(id) ON DELETE CASCADE,
    turn_seq    int NOT NULL,
    seq         int NOT NULL,
    step_key    text NOT NULL,
    type        text NOT NULL
                CHECK (type IN ('plan','model','knowledge','delegation','synthesis')),
    agent_id    uuid,
    agent_name  text,
    status      text NOT NULL DEFAULT 'running'
                CHECK (status IN ('running','succeeded','failed','skipped','canceled')),
    attempt     int NOT NULL DEFAULT 1,
    input       jsonb NOT NULL DEFAULT '{}'::jsonb,
    output      jsonb NOT NULL DEFAULT '{}'::jsonb,
    error       text,
    token_in    bigint NOT NULL DEFAULT 0,
    token_out   bigint NOT NULL DEFAULT 0,
    latency_ms  int,
    started_at  timestamptz NOT NULL DEFAULT now(),
    ended_at    timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (run_id, step_key)
);
CREATE INDEX IF NOT EXISTS ix_run_step_run ON rt.run_step(tenant_id, run_id, turn_seq, seq);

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
           AND c.table_name IN ('run', 'run_turn', 'run_step')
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

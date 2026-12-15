-- 运行时基线：会话、Run、事件、检查点、审批、工具调用、记忆、产物、Outbox。
-- 见 docs/architecture/08-data-model-api.md 第 4.2、5.4、5.5 节。

SET TIME ZONE 'UTC';

CREATE TABLE rt.session (
    id                 uuid PRIMARY KEY,
    tenant_id          uuid NOT NULL,
    user_id            uuid NOT NULL,
    agent_id           uuid NOT NULL,
    agent_version_id   uuid NOT NULL,
    team_id            uuid,
    channel            text NOT NULL DEFAULT 'web',
    title              text,
    status             text NOT NULL DEFAULT 'active'
                       CHECK (status IN ('active','archived','deleted')),
    state_version      bigint NOT NULL DEFAULT 0,
    last_active_at     timestamptz NOT NULL DEFAULT now(),
    metadata           jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_session_user ON rt.session(tenant_id, user_id, last_active_at DESC);
CREATE INDEX ix_session_agent ON rt.session(tenant_id, agent_id, last_active_at DESC);

CREATE TABLE rt.session_summary (
    session_id   uuid PRIMARY KEY,
    tenant_id    uuid NOT NULL,
    summary      text NOT NULL,
    token_count  int NOT NULL DEFAULT 0,
    covered_seq  bigint NOT NULL DEFAULT 0,
    updated_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_session_summary_tenant ON rt.session_summary(tenant_id);

CREATE TABLE rt.run (
    id                 uuid PRIMARY KEY,
    tenant_id          uuid NOT NULL,
    session_id         uuid NOT NULL REFERENCES rt.session(id),
    agent_version_id   uuid NOT NULL,
    team_id            uuid,
    trigger            text NOT NULL DEFAULT 'user_message',
    status             text NOT NULL DEFAULT 'queued'
                       CHECK (status IN ('queued','running','waiting_approval','waiting_input',
                                         'succeeded','failed','canceled','expired')),
    input_ref          text,
    output_ref         text,
    error_code         text,
    error_message      text,
    token_in           bigint NOT NULL DEFAULT 0,
    token_out          bigint NOT NULL DEFAULT 0,
    cost               numeric(18,6) NOT NULL DEFAULT 0,
    attempt            int NOT NULL DEFAULT 0,
    idempotency_key    text,
    lease_owner        text,
    lease_until        timestamptz,
    state_version      bigint NOT NULL DEFAULT 0,
    started_at         timestamptz,
    ended_at           timestamptz,
    created_at         timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_run_queue ON rt.run(tenant_id, status, created_at) WHERE status IN ('queued','running');
CREATE INDEX ix_run_session ON rt.run(session_id, created_at DESC);
CREATE UNIQUE INDEX ux_run_idem ON rt.run(session_id, idempotency_key) WHERE idempotency_key IS NOT NULL;

CREATE TABLE rt.run_event (
    id          uuid NOT NULL,
    tenant_id   uuid NOT NULL,
    run_id      uuid NOT NULL,
    seq         bigint NOT NULL,
    type        text NOT NULL,
    payload     jsonb NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);
CREATE UNIQUE INDEX ux_run_event_seq ON rt.run_event(run_id, seq, created_at);
CREATE INDEX ix_run_event_run ON rt.run_event(run_id, created_at);

CREATE TABLE rt.run_event_2026_12 PARTITION OF rt.run_event
    FOR VALUES FROM ('2026-12-01 00:00:00+00') TO ('2027-01-01 00:00:00+00');
CREATE TABLE rt.run_event_2027_01 PARTITION OF rt.run_event
    FOR VALUES FROM ('2027-01-01 00:00:00+00') TO ('2027-02-01 00:00:00+00');
CREATE TABLE rt.run_event_2027_02 PARTITION OF rt.run_event
    FOR VALUES FROM ('2027-02-01 00:00:00+00') TO ('2027-03-01 00:00:00+00');

CREATE TABLE rt.run_checkpoint (
    id             uuid PRIMARY KEY,
    run_id         uuid NOT NULL,
    tenant_id      uuid NOT NULL,
    seq            bigint NOT NULL,
    state          jsonb NOT NULL DEFAULT '{}'::jsonb,
    state_ref      text,
    state_version  bigint NOT NULL DEFAULT 0,
    created_at     timestamptz NOT NULL DEFAULT now(),
    UNIQUE (run_id, seq)
);
CREATE INDEX ix_run_checkpoint_tenant ON rt.run_checkpoint(tenant_id, run_id);

CREATE TABLE rt.run_input (
    id          uuid PRIMARY KEY,
    run_id      uuid NOT NULL,
    tenant_id   uuid NOT NULL,
    content     jsonb NOT NULL,
    status      text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','consumed','expired')),
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_run_input_status ON rt.run_input(run_id, status);

CREATE TABLE rt.approval (
    id                   uuid PRIMARY KEY,
    tenant_id            uuid NOT NULL,
    run_id               uuid NOT NULL,
    tool_call_id         text NOT NULL,
    tool_ref             text NOT NULL,
    args_digest          text NOT NULL,
    args_preview         jsonb NOT NULL DEFAULT '{}'::jsonb,
    risk_level           text NOT NULL,
    status               text NOT NULL DEFAULT 'pending'
                         CHECK (status IN ('pending','approved','rejected','expired','canceled')),
    required_approvals   int NOT NULL DEFAULT 1,
    approved_count       int NOT NULL DEFAULT 0,
    approver_roles       text[] NOT NULL DEFAULT '{}',
    requested_by         uuid NOT NULL,
    expires_at           timestamptz NOT NULL,
    decided_by           uuid,
    decided_at           timestamptz,
    comment              text,
    created_at           timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_approval_pending ON rt.approval(tenant_id, status, expires_at);

CREATE TABLE rt.approval_decision (
    id            uuid PRIMARY KEY,
    approval_id   uuid NOT NULL REFERENCES rt.approval(id),
    tenant_id     uuid NOT NULL,
    approver_id   uuid NOT NULL,
    decision      text NOT NULL CHECK (decision IN ('approved','rejected')),
    comment       text,
    created_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (approval_id, approver_id)
);
CREATE INDEX ix_approval_decision ON rt.approval_decision(tenant_id, approval_id);

CREATE TABLE rt.tool_invocation (
    id               uuid PRIMARY KEY,
    tenant_id        uuid NOT NULL,
    run_id           uuid NOT NULL,
    step_key         text NOT NULL,
    tool_ref         text NOT NULL,
    args_digest      text NOT NULL,
    idempotency_key  text,
    status           text NOT NULL,
    result_ref       text,
    latency_ms       int,
    error_code       text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (run_id, step_key)
);
CREATE UNIQUE INDEX ux_tool_invocation_idem ON rt.tool_invocation(idempotency_key)
    WHERE idempotency_key IS NOT NULL;

CREATE TABLE rt.memory_item (
    id             uuid PRIMARY KEY,
    tenant_id      uuid NOT NULL,
    scope_type     text NOT NULL CHECK (scope_type IN ('user','agent','session')),
    scope_id       text NOT NULL,
    agent_id       uuid,
    content        text NOT NULL,
    embedding      vector(1024),
    importance     numeric(5,4) NOT NULL DEFAULT 0.5,
    source_run_id  uuid,
    expires_at     timestamptz,
    created_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_memory_scope ON rt.memory_item(tenant_id, scope_type, scope_id);
CREATE INDEX ix_memory_vec ON rt.memory_item
    USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64);

CREATE TABLE rt.artifact (
    id           uuid PRIMARY KEY,
    tenant_id    uuid NOT NULL,
    run_id       uuid NOT NULL,
    name         text NOT NULL,
    mime_type    text NOT NULL,
    size         bigint NOT NULL DEFAULT 0,
    object_key   text NOT NULL,
    checksum     text,
    expires_at   timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_artifact_run ON rt.artifact(tenant_id, run_id);

CREATE TABLE rt.outbox (
    id              uuid PRIMARY KEY,
    aggregate_type  text NOT NULL,
    aggregate_id    text NOT NULL,
    tenant_id       uuid NOT NULL,
    event_type      text NOT NULL,
    payload         jsonb NOT NULL,
    status          text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','sent','failed')),
    retry_count     int NOT NULL DEFAULT 0,
    next_retry_at   timestamptz NOT NULL DEFAULT now(),
    created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_outbox_due ON rt.outbox(status, next_retry_at);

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

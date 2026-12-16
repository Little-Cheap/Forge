-- P1 工单闭环：工单、评论、事件与 SLA。
-- 工单是会话的后续业务对象，仍归 forge-runtime 的 rt schema 所有；
-- 08 文档尚未定义工单表，本轮按详设 3.4 / 7.1 的字段与状态机落地，并回写 README 偏差。

SET TIME ZONE 'UTC';

CREATE TABLE rt.ticket (
    id                    uuid PRIMARY KEY,
    tenant_id             uuid NOT NULL,
    ticket_no             text NOT NULL,
    title                 text NOT NULL,
    description           text,
    type                  text NOT NULL DEFAULT 'consult'
                          CHECK (type IN ('consult','incident','complaint','request','other')),
    priority              text NOT NULL DEFAULT 'P2'
                          CHECK (priority IN ('P0','P1','P2','P3')),
    status                text NOT NULL DEFAULT 'pending'
                          CHECK (status IN ('pending','in_progress','pending_approval',
                                            'pending_confirm','resolved','closed','transferred')),
    source                text NOT NULL DEFAULT 'web_ask'
                          CHECK (source IN ('web_ask','feishu_dm','feishu_group','manual')),
    requester_id          uuid NOT NULL,
    requester_name        text NOT NULL,
    contact               text,
    assignee_id           uuid,
    assignee_name         text,
    group_name            text,
    session_id            uuid REFERENCES rt.session(id),
    -- 转人工时由服务端从会话快照生成，避免客户端伪造上下文。
    session_context       jsonb NOT NULL DEFAULT '{}'::jsonb,
    tags                  jsonb NOT NULL DEFAULT '[]'::jsonb,
    first_response_due_at timestamptz NOT NULL,
    resolve_due_at        timestamptz NOT NULL,
    first_responded_at    timestamptz,
    resolved_at           timestamptz,
    closed_at             timestamptz,
    reopen_count          int NOT NULL DEFAULT 0,
    knowledge_gap         boolean NOT NULL DEFAULT false,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ux_ticket_no UNIQUE (tenant_id, ticket_no)
);

CREATE INDEX ix_ticket_queue ON rt.ticket(tenant_id, status, resolve_due_at);
CREATE INDEX ix_ticket_assignee ON rt.ticket(tenant_id, assignee_id, updated_at DESC);
CREATE INDEX ix_ticket_requester ON rt.ticket(tenant_id, requester_id, updated_at DESC);
CREATE INDEX ix_ticket_filter ON rt.ticket(tenant_id, priority, type, source, updated_at DESC);
CREATE INDEX ix_ticket_overdue ON rt.ticket(tenant_id, resolve_due_at)
    WHERE status IN ('pending','in_progress','pending_approval','pending_confirm');

CREATE TABLE rt.ticket_comment (
    id          uuid PRIMARY KEY,
    tenant_id   uuid NOT NULL,
    ticket_id   uuid NOT NULL REFERENCES rt.ticket(id),
    author_id   uuid NOT NULL,
    author_name text NOT NULL,
    visibility  text NOT NULL DEFAULT 'public'
                CHECK (visibility IN ('public','internal')),
    body        text NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_ticket_comment_ticket ON rt.ticket_comment(tenant_id, ticket_id, created_at);

CREATE TABLE rt.ticket_event (
    id          uuid PRIMARY KEY,
    tenant_id   uuid NOT NULL,
    ticket_id   uuid NOT NULL REFERENCES rt.ticket(id),
    type        text NOT NULL,
    actor_id    uuid,
    actor_name  text,
    from_status text,
    to_status   text,
    detail      jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_ticket_event_ticket ON rt.ticket_event(tenant_id, ticket_id, created_at);

-- 会话与工单关联：转人工后 mode=human，ticket_id 指向最近一次工单。
ALTER TABLE rt.session
    ADD COLUMN ticket_id uuid,
    ADD COLUMN mode text NOT NULL DEFAULT 'ai'
        CHECK (mode IN ('ai','collab','human'));
CREATE INDEX ix_session_ticket ON rt.session(tenant_id, ticket_id) WHERE ticket_id IS NOT NULL;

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
           AND c.table_name IN ('ticket', 'ticket_comment', 'ticket_event')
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

-- P1 知识问答闭环：会话消息与引用、置信度、反馈。
-- 说明：08 文档把消息归入 agentscope 会话状态；P1 为便于查询、反馈与审计，
-- 单独落地 rt.session_message（同属会话状态，后续可迁移到 agentscope 状态存储）。

SET TIME ZONE 'UTC';

CREATE TABLE rt.session_message (
    id              uuid PRIMARY KEY,
    tenant_id       uuid NOT NULL,
    session_id      uuid NOT NULL REFERENCES rt.session(id),
    role            text NOT NULL CHECK (role IN ('user','assistant','system')),
    content         text NOT NULL,
    citations       jsonb NOT NULL DEFAULT '[]'::jsonb,
    confidence      text CHECK (confidence IN ('high','medium','low')),
    status          text NOT NULL DEFAULT 'complete'
                    CHECK (status IN ('complete','failed','canceled')),
    model           text,
    mock            boolean NOT NULL DEFAULT false,
    feedback        text CHECK (feedback IN ('positive','negative')),
    feedback_reason text,
    feedback_comment text,
    latency_ms      int,
    token_in        bigint NOT NULL DEFAULT 0,
    token_out       bigint NOT NULL DEFAULT 0,
    request_id      text,
    created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_session_message_session
    ON rt.session_message(tenant_id, session_id, created_at);
CREATE INDEX ix_session_message_feedback
    ON rt.session_message(tenant_id, feedback, created_at DESC)
    WHERE feedback IS NOT NULL;

DO $$
BEGIN
    EXECUTE 'ALTER TABLE rt.session_message ENABLE ROW LEVEL SECURITY';
    EXECUTE 'ALTER TABLE rt.session_message FORCE ROW LEVEL SECURITY';
    EXECUTE 'DROP POLICY IF EXISTS tenant_isolation ON rt.session_message';
    EXECUTE 'CREATE POLICY tenant_isolation ON rt.session_message USING (tenant_id = current_setting(''forge.tenant_id'', true)::uuid) WITH CHECK (tenant_id = current_setting(''forge.tenant_id'', true)::uuid)';
END
$$;

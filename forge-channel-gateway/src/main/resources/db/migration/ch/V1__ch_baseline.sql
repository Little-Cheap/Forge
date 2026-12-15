-- 渠道基线：身份映射、会话映射、入站/出站消息。见 docs/architecture/08-data-model-api.md 第 4.4 节。

SET TIME ZONE 'UTC';

CREATE TABLE ch.channel_identity (
    id                  uuid PRIMARY KEY,
    tenant_id           uuid NOT NULL,
    channel_account_id  uuid NOT NULL,
    external_user_id    text NOT NULL,
    union_id            text,
    user_id             uuid,
    bind_status         text NOT NULL DEFAULT 'pending'
                        CHECK (bind_status IN ('bound','pending','unbound')),
    bind_method         text,
    bound_at            timestamptz,
    last_active_at      timestamptz,
    metadata            jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, channel_account_id, external_user_id)
);
CREATE INDEX ix_channel_identity_user ON ch.channel_identity(tenant_id, user_id);

CREATE TABLE ch.conversation_binding (
    id                        uuid PRIMARY KEY,
    tenant_id                 uuid NOT NULL,
    channel_account_id        uuid NOT NULL,
    external_conversation_id  text NOT NULL,
    conversation_type         text NOT NULL CHECK (conversation_type IN ('p2p','group','thread')),
    session_id                uuid,
    agent_key                 text NOT NULL DEFAULT 'default',
    created_at                timestamptz NOT NULL DEFAULT now(),
    updated_at                timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, channel_account_id, external_conversation_id, agent_key)
);

CREATE TABLE ch.inbound_message (
    id                        uuid NOT NULL,
    tenant_id                 uuid NOT NULL,
    channel_account_id        uuid NOT NULL,
    external_message_id       text NOT NULL,
    external_conversation_id  text NOT NULL,
    external_user_id          text NOT NULL,
    payload_ref               text,
    status                    text NOT NULL DEFAULT 'received'
                              CHECK (status IN ('received','processing','processed','failed','duplicate')),
    received_at               timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id, received_at),
    UNIQUE (tenant_id, channel_account_id, external_message_id, received_at)
) PARTITION BY RANGE (received_at);

CREATE TABLE ch.inbound_message_2026_12 PARTITION OF ch.inbound_message
    FOR VALUES FROM ('2026-12-01 00:00:00+00') TO ('2027-01-01 00:00:00+00');
CREATE TABLE ch.inbound_message_2027_01 PARTITION OF ch.inbound_message
    FOR VALUES FROM ('2027-01-01 00:00:00+00') TO ('2027-02-01 00:00:00+00');
CREATE TABLE ch.inbound_message_2027_02 PARTITION OF ch.inbound_message
    FOR VALUES FROM ('2027-02-01 00:00:00+00') TO ('2027-03-01 00:00:00+00');

CREATE INDEX ix_inbound_message_status ON ch.inbound_message(tenant_id, status, received_at);

CREATE TABLE ch.outbound_message (
    id                        uuid PRIMARY KEY,
    tenant_id                 uuid NOT NULL,
    channel_account_id        uuid NOT NULL,
    external_conversation_id  text NOT NULL,
    reply_to                  text,
    content_ref               text,
    status                    text NOT NULL DEFAULT 'pending'
                              CHECK (status IN ('pending','sending','sent','failed','dead')),
    retry_count               int NOT NULL DEFAULT 0,
    next_retry_at             timestamptz NOT NULL DEFAULT now(),
    sent_at                   timestamptz,
    error                     text,
    created_at                timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_outbound_message_due ON ch.outbound_message(status, next_retry_at);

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
         WHERE c.table_schema = 'ch'
           AND c.column_name = 'tenant_id'
    LOOP
        EXECUTE format('ALTER TABLE ch.%I ENABLE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('ALTER TABLE ch.%I FORCE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON ch.%I', target.table_name);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON ch.%I USING (tenant_id = current_setting(''forge.tenant_id'', true)::uuid) WITH CHECK (tenant_id = current_setting(''forge.tenant_id'', true)::uuid)',
            target.table_name);
    END LOOP;
END
$$;

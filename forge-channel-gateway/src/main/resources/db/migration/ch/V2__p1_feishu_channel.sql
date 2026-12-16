-- P1 飞书自建应用：应用配置、事件幂等、回调去重、会话/群状态与出站卡片字段。
-- 所有含 tenant_id 的表启用 FORCE RLS；应用密钥只存 AES-256-GCM 密文。

SET TIME ZONE 'UTC';

CREATE TABLE ch.channel_app (
    id                          uuid PRIMARY KEY,
    tenant_id                   uuid NOT NULL,
    channel_type                text NOT NULL DEFAULT 'feishu'
                                CHECK (channel_type IN ('feishu')),
    account_key                 text NOT NULL,
    name                        text NOT NULL,
    app_id                      text,
    secret_cipher               bytea,
    encrypt_key_cipher          bytea,
    verification_token_cipher   bytea,
    public_base_url             text,
    status                      text NOT NULL DEFAULT 'active'
                                CHECK (status IN ('active','disabled')),
    config                      jsonb NOT NULL DEFAULT '{}'::jsonb,
    last_event_at               timestamptz,
    last_verified_at            timestamptz,
    last_error                  text,
    created_at                  timestamptz NOT NULL DEFAULT now(),
    updated_at                  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, channel_type, account_key)
);

-- 事件幂等：event_id 唯一；消息事件另外按 external_message_id 唯一，防止飞书用新 event_id 重推同一条消息。
CREATE TABLE ch.feishu_event (
    id                        uuid PRIMARY KEY,
    tenant_id                 uuid NOT NULL,
    channel_app_id            uuid NOT NULL,
    event_id                  text NOT NULL,
    event_type                text NOT NULL,
    external_message_id       text,
    external_conversation_id  text,
    external_user_id          text,
    status                    text NOT NULL DEFAULT 'received'
                              CHECK (status IN ('received','processing','processed','ignored',
                                                'dropped_out_of_order','failed','duplicate')),
    payload                   jsonb NOT NULL DEFAULT '{}'::jsonb,
    error                     text,
    received_at               timestamptz NOT NULL DEFAULT now(),
    processed_at              timestamptz,
    UNIQUE (tenant_id, channel_app_id, event_id)
);
CREATE UNIQUE INDEX ux_feishu_event_message
    ON ch.feishu_event(tenant_id, channel_app_id, external_message_id)
    WHERE external_message_id IS NOT NULL;
CREATE INDEX ix_feishu_event_recent
    ON ch.feishu_event(tenant_id, received_at DESC);

-- 回调 nonce 与卡片按钮去重：TTL 由 expires_at 控制，定期清理可由运维任务完成。
CREATE TABLE ch.callback_dedupe (
    tenant_id        uuid NOT NULL,
    channel_app_id   uuid NOT NULL,
    dedupe_key       text NOT NULL,
    expires_at       timestamptz NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, channel_app_id, dedupe_key)
);
CREATE INDEX ix_callback_dedupe_expires ON ch.callback_dedupe(expires_at);

ALTER TABLE ch.conversation_binding
    ADD COLUMN status text NOT NULL DEFAULT 'pending'
        CHECK (status IN ('pending','active','invalid')),
    ADD COLUMN external_name text,
    ADD COLUMN last_message_at timestamptz,
    ADD COLUMN last_message_id text;

ALTER TABLE ch.channel_identity
    ADD COLUMN display_name text,
    ADD COLUMN bind_attempt text;

-- 飞书群聊按群共享授权，但运行时会话必须按成员隔离：这里单独保存成员级会话映射。
CREATE TABLE ch.conversation_session (
    id                        uuid PRIMARY KEY,
    tenant_id                 uuid NOT NULL,
    channel_app_id            uuid NOT NULL,
    external_conversation_id  text NOT NULL,
    external_user_id          text NOT NULL,
    agent_key                 text NOT NULL DEFAULT 'default',
    session_id                uuid NOT NULL,
    created_at                timestamptz NOT NULL DEFAULT now(),
    updated_at                timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, channel_app_id, external_conversation_id, external_user_id, agent_key)
);
CREATE INDEX ix_conversation_session_user
    ON ch.conversation_session(tenant_id, channel_app_id, external_user_id, updated_at DESC);

ALTER TABLE ch.outbound_message
    ADD COLUMN channel_app_id uuid,
    ADD COLUMN receive_id text,
    ADD COLUMN receive_id_type text,
    ADD COLUMN msg_type text,
    ADD COLUMN card jsonb,
    ADD COLUMN text_content text,
    ADD COLUMN notify_key text,
    ADD COLUMN external_message_id text;

CREATE UNIQUE INDEX ux_outbound_notify
    ON ch.outbound_message(tenant_id, channel_app_id, notify_key)
    WHERE notify_key IS NOT NULL;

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

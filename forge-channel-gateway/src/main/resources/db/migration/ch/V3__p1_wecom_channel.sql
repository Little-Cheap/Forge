-- P1 企业微信自建应用：扩展 channel_app 渠道类型、事件幂等表与出站格式约束。
-- 复用 ch.channel_app：app_id=corpId、secret_cipher=secret、encrypt_key_cipher=EncodingAESKey、
-- verification_token_cipher=回调 Token；AgentId 等放 config jsonb。
-- 所有含 tenant_id 的表启用 FORCE RLS，与飞书渠道保持一致。

SET TIME ZONE 'UTC';

ALTER TABLE ch.channel_app DROP CONSTRAINT IF EXISTS channel_app_channel_type_check;
ALTER TABLE ch.channel_app
    ADD CONSTRAINT channel_app_channel_type_check
        CHECK (channel_type IN ('feishu', 'wecom'));

-- 事件幂等：event_key（消息 MsgId 或 事件名+发送人+时间）唯一，
-- external_message_id 再唯一一次，防止企业微信换事件 ID 重推同一条消息。
CREATE TABLE ch.wecom_event (
    id                        uuid PRIMARY KEY,
    tenant_id                 uuid NOT NULL,
    channel_app_id            uuid NOT NULL,
    event_key                 text NOT NULL,
    event_type                text NOT NULL,
    msg_type                  text,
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
    UNIQUE (tenant_id, channel_app_id, event_key)
);
CREATE UNIQUE INDEX ux_wecom_event_message
    ON ch.wecom_event(tenant_id, channel_app_id, external_message_id)
    WHERE external_message_id IS NOT NULL;
CREATE INDEX ix_wecom_event_recent
    ON ch.wecom_event(tenant_id, received_at DESC);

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

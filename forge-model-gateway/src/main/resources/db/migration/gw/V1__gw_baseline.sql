-- 模型网关基线：用量、配额计数、价格表、供应商凭据、请求租约。
-- 见 docs/architecture/08-data-model-api.md 第 4.5、5.7 节。

SET TIME ZONE 'UTC';

CREATE TABLE gw.usage_record (
    id                uuid NOT NULL,
    request_id        text NOT NULL,
    tenant_id         uuid NOT NULL,
    agent_id          text,
    run_id            uuid,
    user_id           uuid,
    alias             text NOT NULL,
    provider          text NOT NULL,
    model             text NOT NULL,
    input_tokens      bigint NOT NULL DEFAULT 0,
    cached_tokens     bigint NOT NULL DEFAULT 0,
    output_tokens     bigint NOT NULL DEFAULT 0,
    reasoning_tokens  bigint NOT NULL DEFAULT 0,
    price_version     text NOT NULL,
    cost              numeric(18,6) NOT NULL DEFAULT 0,
    currency          text NOT NULL DEFAULT 'CNY',
    latency_ms        int,
    ttft_ms           int,
    status            text NOT NULL,
    estimated         boolean NOT NULL DEFAULT false,
    created_at        timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

CREATE TABLE gw.usage_record_2026_12 PARTITION OF gw.usage_record
    FOR VALUES FROM ('2026-12-01 00:00:00+00') TO ('2027-01-01 00:00:00+00');
CREATE TABLE gw.usage_record_2027_01 PARTITION OF gw.usage_record
    FOR VALUES FROM ('2027-01-01 00:00:00+00') TO ('2027-02-01 00:00:00+00');
CREATE TABLE gw.usage_record_2027_02 PARTITION OF gw.usage_record
    FOR VALUES FROM ('2027-02-01 00:00:00+00') TO ('2027-03-01 00:00:00+00');

CREATE INDEX ix_usage_tenant_time ON gw.usage_record(tenant_id, created_at);
CREATE UNIQUE INDEX ux_usage_request ON gw.usage_record(request_id, created_at);

CREATE TABLE gw.quota_counter (
    tenant_id       uuid NOT NULL,
    subject_type    text NOT NULL CHECK (subject_type IN ('tenant','agent','user')),
    subject_id      text NOT NULL,
    period_key      text NOT NULL,
    used_tokens     bigint NOT NULL DEFAULT 0,
    used_requests   bigint NOT NULL DEFAULT 0,
    used_cost       numeric(18,6) NOT NULL DEFAULT 0,
    version         bigint NOT NULL DEFAULT 0,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, subject_type, subject_id, period_key)
);

-- 全局价格表，不含 tenant_id，不启用 RLS。
CREATE TABLE gw.model_price (
    id                   uuid PRIMARY KEY,
    provider             text NOT NULL,
    model                text NOT NULL,
    input_price          numeric(18,6) NOT NULL DEFAULT 0,
    output_price         numeric(18,6) NOT NULL DEFAULT 0,
    cached_input_price   numeric(18,6) NOT NULL DEFAULT 0,
    currency             text NOT NULL DEFAULT 'CNY',
    effective_from       timestamptz NOT NULL DEFAULT now(),
    effective_to         timestamptz,
    UNIQUE (provider, model, effective_from)
);

CREATE TABLE gw.provider_credential (
    id           uuid PRIMARY KEY,
    tenant_id    uuid NOT NULL,
    provider     text NOT NULL,
    ciphertext   bytea NOT NULL,
    kms_key_id   text,
    status       text NOT NULL DEFAULT 'active' CHECK (status IN ('active','disabled')),
    fingerprint  text NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_provider_credential_tenant ON gw.provider_credential(tenant_id, provider, status);

CREATE TABLE gw.request_lease (
    request_id       text PRIMARY KEY,
    tenant_id        uuid NOT NULL,
    reserved_tokens  bigint NOT NULL DEFAULT 0,
    expires_at       timestamptz NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_request_lease_expiry ON gw.request_lease(expires_at);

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
         WHERE c.table_schema = 'gw'
           AND c.column_name = 'tenant_id'
    LOOP
        EXECUTE format('ALTER TABLE gw.%I ENABLE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('ALTER TABLE gw.%I FORCE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON gw.%I', target.table_name);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON gw.%I USING (tenant_id = current_setting(''forge.tenant_id'', true)::uuid) WITH CHECK (tenant_id = current_setting(''forge.tenant_id'', true)::uuid)',
            target.table_name);
    END LOOP;
END
$$;

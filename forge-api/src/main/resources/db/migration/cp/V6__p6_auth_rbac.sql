-- P6 真实登录鉴权：本地密码、OIDC 登录态、会话与 CSRF。
-- 说明：cp.tenant_directory 是唯一不启用 RLS 的表，只保存“租户短码 -> 租户 ID”的路由信息，
-- 供登录前（尚无租户上下文）解析租户使用，不含任何业务数据；业务表仍全部强制 RLS。
SET TIME ZONE 'UTC';

ALTER TABLE cp."user" ADD COLUMN IF NOT EXISTS password_hash text;
ALTER TABLE cp."user" ADD COLUMN IF NOT EXISTS password_updated_at timestamptz;

CREATE TABLE cp.tenant_directory (
    code          text PRIMARY KEY,
    tenant_id     uuid NOT NULL REFERENCES cp.tenant(id),
    status        text NOT NULL DEFAULT 'active' CHECK (status IN ('active','suspended','deleted')),
    idp_issuer    text,
    idp_client_id text,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ux_tenant_directory_tenant ON cp.tenant_directory(tenant_id);

-- 回填既有租户；迁移连接为表 owner，临时取消 FORCE 才能在没有租户上下文时读取 cp.tenant。
ALTER TABLE cp.tenant NO FORCE ROW LEVEL SECURITY;
INSERT INTO cp.tenant_directory (code, tenant_id, status)
SELECT code, id, status FROM cp.tenant
ON CONFLICT (code) DO NOTHING;
ALTER TABLE cp.tenant FORCE ROW LEVEL SECURITY;

-- 服务端会话：仅保存会话与吊销状态，令牌本身放在 HttpOnly Cookie 中。
CREATE TABLE cp.auth_session (
    id           uuid PRIMARY KEY,
    tenant_id    uuid NOT NULL REFERENCES cp.tenant(id),
    user_id      uuid NOT NULL,
    auth_method  text NOT NULL CHECK (auth_method IN ('local','oidc')),
    csrf_token   text NOT NULL,
    ip           inet,
    user_agent   text,
    created_at   timestamptz NOT NULL DEFAULT now(),
    expires_at   timestamptz NOT NULL,
    revoked_at   timestamptz
);
CREATE INDEX ix_auth_session_tenant ON cp.auth_session(tenant_id, user_id, created_at DESC);

-- OIDC 登录事务：state/nonce/PKCE verifier 一次性使用，10 分钟过期。
CREATE TABLE cp.auth_login_state (
    state         text PRIMARY KEY,
    tenant_id     uuid NOT NULL REFERENCES cp.tenant(id),
    nonce         text NOT NULL,
    code_verifier text NOT NULL,
    redirect_uri  text NOT NULL,
    return_to     text,
    created_at    timestamptz NOT NULL DEFAULT now(),
    expires_at    timestamptz NOT NULL
);
CREATE INDEX ix_auth_login_state_expires ON cp.auth_login_state(expires_at);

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
         WHERE c.table_schema = 'cp'
           AND c.table_name IN ('auth_session', 'auth_login_state')
           AND c.column_name = 'tenant_id'
    LOOP
        EXECUTE format('ALTER TABLE cp.%I ENABLE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('ALTER TABLE cp.%I FORCE ROW LEVEL SECURITY', target.table_name);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON cp.%I', target.table_name);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON cp.%I USING (tenant_id = current_setting(''forge.tenant_id'', true)::uuid) WITH CHECK (tenant_id = current_setting(''forge.tenant_id'', true)::uuid)',
            target.table_name);
    END LOOP;
END
$$;

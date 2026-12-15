-- 控制面基线：租户、用户、角色、Agent/Team、MCP、渠道配置、模型路由、配额、功能开关。
-- 应用平台表（cp.app*）按 07 文档只冻结 DDL，不在 P0 执行迁移。
-- 表结构来源：docs/architecture/08-data-model-api.md 第 4.1、5.1、5.2、5.3 节。

SET TIME ZONE 'UTC';

CREATE TABLE cp.tenant (
    id                uuid PRIMARY KEY,
    code              text NOT NULL CHECK (code ~ '^[a-z][a-z0-9-]{2,31}$'),
    name              text NOT NULL,
    status            text NOT NULL DEFAULT 'active'
                      CHECK (status IN ('active','suspended','deleted')),
    isolation_level   text NOT NULL DEFAULT 'L0' CHECK (isolation_level IN ('L0','L1','L2')),
    region            text NOT NULL DEFAULT 'cn-shanghai',
    plan              text NOT NULL DEFAULT 'standard',
    idp_config_id     uuid,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    deleted_at        timestamptz,
    UNIQUE (code)
);

CREATE TABLE cp.tenant_setting (
    tenant_id   uuid NOT NULL REFERENCES cp.tenant(id),
    key         text NOT NULL,
    value       jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, key)
);

CREATE TABLE cp."user" (
    id             uuid PRIMARY KEY,
    tenant_id      uuid NOT NULL REFERENCES cp.tenant(id),
    idp_subject    text,
    email          text,
    phone          text,
    display_name   text NOT NULL,
    avatar_url     text,
    departments    text[] NOT NULL DEFAULT '{}',
    clearance      text NOT NULL DEFAULT 'internal'
                   CHECK (clearance IN ('public','internal','confidential')),
    status         text NOT NULL DEFAULT 'active'
                   CHECK (status IN ('active','disabled','invited')),
    last_login_at  timestamptz,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ux_user_idp ON cp."user"(tenant_id, idp_subject) WHERE idp_subject IS NOT NULL;
CREATE UNIQUE INDEX ux_user_email ON cp."user"(tenant_id, lower(email)) WHERE email IS NOT NULL;
CREATE INDEX ix_user_dept ON cp."user" USING gin(departments);

CREATE TABLE cp.role (
    id          uuid PRIMARY KEY,
    tenant_id   uuid NOT NULL REFERENCES cp.tenant(id),
    key         text NOT NULL,
    name        text NOT NULL,
    builtin     boolean NOT NULL DEFAULT false,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, key)
);

-- 全局权限点，不含 tenant_id，不启用 RLS，仅平台角色可写。
CREATE TABLE cp.permission (
    key         text PRIMARY KEY,
    resource    text NOT NULL,
    action      text NOT NULL,
    description text
);

CREATE TABLE cp.role_permission (
    role_id        uuid NOT NULL REFERENCES cp.role(id) ON DELETE CASCADE,
    permission_key text NOT NULL REFERENCES cp.permission(key),
    PRIMARY KEY (role_id, permission_key)
);

CREATE TABLE cp.role_binding (
    id            uuid PRIMARY KEY,
    tenant_id     uuid NOT NULL REFERENCES cp.tenant(id),
    subject_type  text NOT NULL CHECK (subject_type IN ('user','group','service_account','agent')),
    subject_id    text NOT NULL,
    role_id       uuid NOT NULL REFERENCES cp.role(id),
    scope_type    text NOT NULL DEFAULT 'tenant'
                  CHECK (scope_type IN ('tenant','department','agent','knowledge_base')),
    scope_id      text,
    created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_role_binding_subject ON cp.role_binding(tenant_id, subject_id);
CREATE INDEX ix_role_binding_scope ON cp.role_binding(tenant_id, scope_type, scope_id);

CREATE TABLE cp.idp_config (
    id            uuid PRIMARY KEY,
    tenant_id     uuid NOT NULL REFERENCES cp.tenant(id),
    protocol      text NOT NULL CHECK (protocol IN ('oidc','saml')),
    issuer        text NOT NULL,
    client_id     text NOT NULL,
    secret_ref    text,
    attr_mapping  jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, protocol)
);

-- 平台运维账号，跨租户，不含 tenant_id。
CREATE TABLE cp.platform_user (
    id            uuid PRIMARY KEY,
    email         text NOT NULL,
    idp_subject   text,
    status        text NOT NULL DEFAULT 'active' CHECK (status IN ('active','disabled')),
    mfa_enabled   boolean NOT NULL DEFAULT true,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (email)
);

CREATE TABLE cp.service_account (
    id            uuid PRIMARY KEY,
    tenant_id     uuid NOT NULL REFERENCES cp.tenant(id),
    name          text NOT NULL,
    key_id        text NOT NULL,
    secret_hash   text NOT NULL,
    scopes        text[] NOT NULL DEFAULT '{}',
    expires_at    timestamptz,
    last_used_at  timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (key_id)
);
CREATE INDEX ix_service_account_tenant ON cp.service_account(tenant_id);

CREATE TABLE cp.agent (
    id                 uuid PRIMARY KEY,
    tenant_id          uuid NOT NULL REFERENCES cp.tenant(id),
    key                text NOT NULL,
    name               text NOT NULL,
    description        text,
    owner_id           uuid NOT NULL,
    current_version_id uuid,
    visibility         text NOT NULL DEFAULT 'tenant'
                       CHECK (visibility IN ('private','team','tenant')),
    status             text NOT NULL DEFAULT 'active'
                       CHECK (status IN ('active','archived')),
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    deleted_at         timestamptz,
    UNIQUE (tenant_id, key)
);

CREATE TABLE cp.agent_version (
    id              uuid PRIMARY KEY,
    agent_id        uuid NOT NULL REFERENCES cp.agent(id),
    tenant_id       uuid NOT NULL,
    version         int NOT NULL,
    spec            jsonb NOT NULL,
    prompt_digest   text,
    schema_version  text NOT NULL DEFAULT 'forge/v1',
    status          text NOT NULL DEFAULT 'draft'
                    CHECK (status IN ('draft','published','deprecated')),
    changelog       text,
    created_by      uuid NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    published_at    timestamptz,
    UNIQUE (agent_id, version)
);
CREATE INDEX ix_agent_version_status ON cp.agent_version(tenant_id, status, created_at DESC);

CREATE TABLE cp.team (
    id           uuid PRIMARY KEY,
    tenant_id    uuid NOT NULL REFERENCES cp.tenant(id),
    key          text NOT NULL,
    name         text NOT NULL,
    description  text,
    topology     text NOT NULL CHECK (topology IN ('supervisor','pipeline')),
    spec         jsonb NOT NULL DEFAULT '{}'::jsonb,
    version      int NOT NULL DEFAULT 1,
    status       text NOT NULL DEFAULT 'active' CHECK (status IN ('active','archived')),
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, key)
);

CREATE TABLE cp.team_member (
    team_id         uuid NOT NULL REFERENCES cp.team(id) ON DELETE CASCADE,
    agent_id        uuid NOT NULL REFERENCES cp.agent(id),
    tenant_id       uuid NOT NULL REFERENCES cp.tenant(id),
    role            text NOT NULL,
    delegation      jsonb NOT NULL DEFAULT '{}'::jsonb,
    max_concurrency int NOT NULL DEFAULT 1,
    PRIMARY KEY (team_id, agent_id)
);
CREATE INDEX ix_team_member_tenant ON cp.team_member(tenant_id);

CREATE TABLE cp.credential (
    id           uuid PRIMARY KEY,
    tenant_id    uuid NOT NULL REFERENCES cp.tenant(id),
    name         text NOT NULL,
    type         text NOT NULL,
    ciphertext   bytea NOT NULL,
    kms_key_id   text,
    fingerprint  text NOT NULL,
    rotation_at  timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, name)
);

CREATE TABLE cp.mcp_server (
    id             uuid PRIMARY KEY,
    tenant_id      uuid NOT NULL REFERENCES cp.tenant(id),
    key            text NOT NULL,
    name           text NOT NULL,
    transport      text NOT NULL CHECK (transport IN ('streamable_http','sse')),
    endpoint       text NOT NULL,
    auth_type      text NOT NULL CHECK (auth_type IN ('none','bearer','api_key','oauth2_client_credentials')),
    secret_ref     text,
    risk_level     text NOT NULL DEFAULT 'medium' CHECK (risk_level IN ('low','medium','high','critical')),
    status         text NOT NULL DEFAULT 'draft'
                   CHECK (status IN ('draft','pending_review','approved','published','deprecated','disabled')),
    allowed_hosts  text[] NOT NULL DEFAULT '{}',
    limits         jsonb NOT NULL DEFAULT '{}'::jsonb,
    health         jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_by     uuid NOT NULL,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, key)
);

CREATE TABLE cp.mcp_tool (
    id              uuid PRIMARY KEY,
    server_id       uuid NOT NULL REFERENCES cp.mcp_server(id) ON DELETE CASCADE,
    tenant_id       uuid NOT NULL,
    name            text NOT NULL,
    description     text NOT NULL,
    input_schema    jsonb NOT NULL,
    output_schema   jsonb,
    risk_level      text NOT NULL DEFAULT 'medium',
    default_policy  text NOT NULL DEFAULT 'approval'
                    CHECK (default_policy IN ('allow','approval','deny')),
    schema_hash     text NOT NULL,
    enabled         boolean NOT NULL DEFAULT true,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (server_id, name)
);
CREATE INDEX ix_mcp_tool_tenant ON cp.mcp_tool(tenant_id, enabled);

CREATE TABLE cp.tool_policy (
    id            uuid PRIMARY KEY,
    tenant_id     uuid NOT NULL REFERENCES cp.tenant(id),
    subject_type  text NOT NULL CHECK (subject_type IN ('tenant','user','role','agent')),
    subject_id    text NOT NULL,
    tool_ref      text NOT NULL,
    decision      text NOT NULL CHECK (decision IN ('allow','approval','deny')),
    constraints   jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_tool_policy_subject ON cp.tool_policy(tenant_id, subject_type, subject_id);

CREATE TABLE cp.channel_account (
    id            uuid PRIMARY KEY,
    tenant_id     uuid NOT NULL REFERENCES cp.tenant(id),
    channel_type  text NOT NULL CHECK (channel_type IN ('web','feishu','wecom','wechat')),
    key           text NOT NULL,
    name          text NOT NULL,
    app_id        text,
    secret_ref    text,
    config        jsonb NOT NULL DEFAULT '{}'::jsonb,
    status        text NOT NULL DEFAULT 'active' CHECK (status IN ('active','disabled')),
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, channel_type, key)
);

CREATE TABLE cp.model_route (
    id          uuid PRIMARY KEY,
    tenant_id   uuid NOT NULL REFERENCES cp.tenant(id),
    alias       text NOT NULL,
    strategy    text NOT NULL DEFAULT 'priority-weighted',
    routes      jsonb NOT NULL DEFAULT '[]'::jsonb,
    limits      jsonb NOT NULL DEFAULT '{}'::jsonb,
    version     int NOT NULL DEFAULT 1,
    enabled     boolean NOT NULL DEFAULT true,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, alias)
);

CREATE TABLE cp.quota_policy (
    id             uuid PRIMARY KEY,
    tenant_id      uuid NOT NULL REFERENCES cp.tenant(id),
    subject_type   text NOT NULL CHECK (subject_type IN ('tenant','agent','user')),
    subject_id     text,
    period         text NOT NULL CHECK (period IN ('day','month')),
    token_limit    bigint,
    request_limit  bigint,
    cost_limit     numeric(18,6),
    action         text NOT NULL DEFAULT 'reject' CHECK (action IN ('reject','downgrade')),
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, subject_type, subject_id, period)
);

CREATE TABLE cp.feature_flag (
    key         text NOT NULL,
    tenant_id   uuid NOT NULL REFERENCES cp.tenant(id),
    enabled     boolean NOT NULL DEFAULT false,
    config      jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (key, tenant_id)
);

-- 租户表统一启用 RLS：失败关闭，未设置 forge.tenant_id 时看不到任何行，也无法写入。
ALTER TABLE cp.tenant ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.tenant FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cp.tenant
    USING (id = current_setting('forge.tenant_id', true)::uuid)
    WITH CHECK (id = current_setting('forge.tenant_id', true)::uuid);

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

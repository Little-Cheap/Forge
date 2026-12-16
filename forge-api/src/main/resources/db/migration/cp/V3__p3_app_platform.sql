-- P3 应用平台：应用、不可变版本、部署、触发器、访问路由与访问策略。
-- 结构来源：docs/architecture/07-app-platform.md 第 2、3、7 节；访问路由/策略为 P3 新增。
SET TIME ZONE 'UTC';

CREATE TABLE cp.app (
    id            uuid PRIMARY KEY,
    tenant_id     uuid NOT NULL REFERENCES cp.tenant(id),
    key           text NOT NULL CHECK (key ~ '^[a-z][a-z0-9-]{2,31}$'),
    name          text NOT NULL,
    description   text,
    template_key  text,
    owner_id      uuid NOT NULL,
    status        text NOT NULL DEFAULT 'active' CHECK (status IN ('active','archived')),
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, key)
);

CREATE TABLE cp.app_version (
    id              uuid PRIMARY KEY,
    app_id          uuid NOT NULL REFERENCES cp.app(id) ON DELETE CASCADE,
    tenant_id       uuid NOT NULL REFERENCES cp.tenant(id),
    version         int NOT NULL CHECK (version > 0),
    spec            jsonb NOT NULL,
    schema_version  text NOT NULL DEFAULT 'forge/v1',
    bundle_digest   text,
    status          text NOT NULL DEFAULT 'draft'
                    CHECK (status IN ('draft','published','deprecated')),
    changelog       text,
    created_by      uuid NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    published_at    timestamptz,
    UNIQUE (app_id, version)
);
CREATE INDEX ix_app_version_latest ON cp.app_version(tenant_id, app_id, version DESC);
CREATE INDEX ix_app_version_status ON cp.app_version(tenant_id, status, created_at DESC);

CREATE TABLE cp.app_deployment (
    id              uuid PRIMARY KEY,
    app_id          uuid NOT NULL REFERENCES cp.app(id) ON DELETE CASCADE,
    app_version_id  uuid NOT NULL REFERENCES cp.app_version(id),
    tenant_id       uuid NOT NULL REFERENCES cp.tenant(id),
    environment     text NOT NULL CHECK (environment IN ('dev','staging','prod')),
    driver          text NOT NULL,
    unit_ref        text,
    access_url      text,
    status          text NOT NULL
                    CHECK (status IN ('pending','deploying','active','rendered','failed','superseded','rolled_back')),
    health          jsonb NOT NULL DEFAULT '{}'::jsonb,
    runtime         jsonb NOT NULL DEFAULT '{}'::jsonb,
    failure_reason  text,
    previous_id     uuid REFERENCES cp.app_deployment(id),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_app_deployment_app ON cp.app_deployment(tenant_id, app_id, environment, created_at DESC);
CREATE INDEX ix_app_deployment_active ON cp.app_deployment(tenant_id, app_id, environment, status);

CREATE TABLE cp.app_trigger (
    id              uuid PRIMARY KEY,
    app_id          uuid NOT NULL REFERENCES cp.app(id) ON DELETE CASCADE,
    app_version_id  uuid NOT NULL REFERENCES cp.app_version(id) ON DELETE CASCADE,
    tenant_id       uuid NOT NULL REFERENCES cp.tenant(id),
    type            text NOT NULL CHECK (type IN ('webhook','schedule','channel','event')),
    key             text NOT NULL,
    config          jsonb NOT NULL DEFAULT '{}'::jsonb,
    enabled         boolean NOT NULL DEFAULT true,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (app_id, app_version_id, key)
);
CREATE INDEX ix_app_trigger_version ON cp.app_trigger(tenant_id, app_version_id, enabled);

CREATE TABLE cp.app_route (
    id             uuid PRIMARY KEY,
    tenant_id      uuid NOT NULL REFERENCES cp.tenant(id),
    app_id         uuid NOT NULL REFERENCES cp.app(id) ON DELETE CASCADE,
    deployment_id  uuid NOT NULL REFERENCES cp.app_deployment(id),
    environment    text NOT NULL CHECK (environment IN ('dev','staging','prod')),
    path           text NOT NULL,
    access_url     text NOT NULL,
    status         text NOT NULL DEFAULT 'active' CHECK (status IN ('active','inactive')),
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    UNIQUE (app_id, environment)
);

CREATE TABLE cp.app_access_policy (
    id               uuid PRIMARY KEY,
    tenant_id        uuid NOT NULL REFERENCES cp.tenant(id),
    app_id           uuid NOT NULL REFERENCES cp.app(id) ON DELETE CASCADE,
    visibility       text NOT NULL DEFAULT 'tenant'
                     CHECK (visibility IN ('private','roles','tenant')),
    roles            text[] NOT NULL DEFAULT '{}',
    allow_anonymous  boolean NOT NULL DEFAULT false,
    updated_by       uuid,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (app_id)
);

-- 统一启用 RLS：失败关闭；未设置 forge.tenant_id 时读写都被拒绝。
ALTER TABLE cp.app ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.app FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cp.app
    USING (tenant_id = current_setting('forge.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('forge.tenant_id', true)::uuid);

ALTER TABLE cp.app_version ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.app_version FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cp.app_version
    USING (tenant_id = current_setting('forge.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('forge.tenant_id', true)::uuid);

ALTER TABLE cp.app_deployment ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.app_deployment FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cp.app_deployment
    USING (tenant_id = current_setting('forge.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('forge.tenant_id', true)::uuid);

ALTER TABLE cp.app_trigger ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.app_trigger FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cp.app_trigger
    USING (tenant_id = current_setting('forge.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('forge.tenant_id', true)::uuid);

ALTER TABLE cp.app_route ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.app_route FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cp.app_route
    USING (tenant_id = current_setting('forge.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('forge.tenant_id', true)::uuid);

ALTER TABLE cp.app_access_policy ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.app_access_policy FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cp.app_access_policy
    USING (tenant_id = current_setting('forge.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('forge.tenant_id', true)::uuid);

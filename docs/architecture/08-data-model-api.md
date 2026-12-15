# 08 数据模型与 API 契约

## 1. 通用约定

| 项 | 约定 |
| --- | --- |
| 主键 | `uuid`（应用生成 UUIDv7 或 ULID），按时间有序，避免热点 |
| 业务键 | 小写短横线/下划线，租户内唯一，如 `agent.key` |
| 租户列 | 所有含租户数据的表必须有 `tenant_id uuid NOT NULL`，并启用 RLS；`cp.tenant` 以 `id` 标识租户，`cp.permission`/`cp.model_price` 等全局表除外 |
| 时间 | 数据库 `timestamptz`，统一 UTC；API 使用 ISO-8601（`2026-12-15T10:00:00Z`） |
| 金额 | `NUMERIC(18,6)`，币种单独列；禁止浮点 |
| 枚举 | 存 `text` + `CHECK` 约束，应用层用枚举映射，避免数据库自定义类型升级困难 |
| 软删 | 用户可见资源用 `deleted_at`；审计、用量、事件不删除 |
| JSON | 弹性配置用 `jsonb`，必须带 `schemaVersion` 字段，应用层校验 |
| 命名 | 表/列 `snake_case`；API JSON `camelCase` |
| 迁移 | Flyway，按 schema 分目录；只做 expand/contract，不在同一版本删列 |
| 时区 | 业务展示按租户时区，存储一律 UTC |

## 2. Schema 与角色

| Schema | 归属服务 | 主要内容 |
| --- | --- | --- |
| `cp` | `forge-api` | 租户、用户、角色、Agent/Team、MCP 注册、渠道账号、模型路由、配额、应用 |
| `rt` | `forge-runtime` | 会话、Run、事件、检查点、审批、工具调用、记忆、产物 |
| `kb` | `forge-runtime` | 知识库、文档、分块、摄取任务 |
| `ch` | `forge-channel-gateway` | 渠道身份、会话绑定、入站/出站消息 |
| `gw` | `forge-model-gateway` | 用量、配额计数、价格、供应商凭据、请求租约 |
| `audit` | `forge-api` | 审计日志与哈希链头 |

数据库角色：

| 角色 | 权限 |
| --- | --- |
| `forge_api` | `cp`、`audit` 读写；通过内部 API 访问其他域 |
| `forge_runtime` | `rt`、`kb` 读写 |
| `forge_channel` | `ch` 读写 |
| `forge_gateway` | `gw` 读写 |
| `forge_readonly` | 只读，供 BI/排障，默认脱敏视图 |
| `forge_platform` | `BYPASSRLS`，仅运维通道，强制审计 |

初始化数据库时执行 `CREATE EXTENSION IF NOT EXISTS vector;`；全文检索如需中文分词，安装 `pg_jieba`/`zhparser` 并在摄取阶段写入 `tsv`，示例中的查询需替换为对应分词配置。

## 3. 领域关系

```mermaid
erDiagram
    TENANT ||--o{ USER : has
    TENANT ||--o{ AGENT : owns
    AGENT ||--o{ AGENT_VERSION : versions
    TENANT ||--o{ TEAM : owns
    TEAM ||--o{ TEAM_MEMBER : includes
    TENANT ||--o{ MCP_SERVER : registers
    MCP_SERVER ||--o{ MCP_TOOL : exposes
    TENANT ||--o{ CHANNEL_ACCOUNT : configures
    CHANNEL_ACCOUNT ||--o{ CHANNEL_IDENTITY : maps
    USER ||--o{ SESSION : starts
    AGENT_VERSION ||--o{ SESSION : serves
    SESSION ||--o{ RUN : contains
    RUN ||--o{ RUN_EVENT : emits
    RUN ||--o{ APPROVAL : requires
    RUN ||--o{ TOOL_INVOCATION : invokes
    RUN ||--o{ ARTIFACT : produces
    TENANT ||--o{ KNOWLEDGE_BASE : owns
    KNOWLEDGE_BASE ||--o{ DOCUMENT : contains
    DOCUMENT ||--o{ DOCUMENT_CHUNK : splits
```

## 4. 表清单

### 4.1 `cp` 控制面

| 表 | 用途 | 关键列 | 索引/约束 |
| --- | --- | --- | --- |
| `tenant` | 租户 | `id, code, name, status, isolation_level, region, plan` | `UNIQUE(code)` |
| `tenant_setting` | 租户配置 | `tenant_id, key, value jsonb` | `PK(tenant_id,key)` |
| `user` | 租户用户 | `id, tenant_id, idp_subject, email, display_name, status, departments text[], clearance` | `UNIQUE(tenant_id, idp_subject)`；`(tenant_id, email)` |
| `role` | 角色 | `id, tenant_id, key, name, builtin` | `UNIQUE(tenant_id,key)` |
| `permission` | 权限点 | `key, resource, action` | `PK(key)` |
| `role_permission` | 角色-权限 | `role_id, permission_key` | `PK(role_id,permission_key)` |
| `role_binding` | 授权 | `id, tenant_id, subject_type, subject_id, role_id, scope_type, scope_id` | `(tenant_id, subject_id)`；`(tenant_id, scope_type, scope_id)` |
| `idp_config` | 企业 IdP | `id, tenant_id, protocol, issuer, client_id, secret_ref, attr_mapping` | `UNIQUE(tenant_id, protocol)` |
| `platform_user` | 平台运维账号 | `id, email, idp_subject, status, mfa_enabled` | `UNIQUE(email)` |
| `service_account` | API Key | `id, tenant_id, name, key_id, secret_hash, scopes text[], expires_at` | `UNIQUE(key_id)` |
| `agent` | Agent 身份 | `id, tenant_id, key, name, status, owner_id, current_version_id, visibility` | `UNIQUE(tenant_id,key)` |
| `agent_version` | 不可变版本 | `id, agent_id, tenant_id, version, spec jsonb, prompt_digest, status, created_by` | `UNIQUE(agent_id,version)` |
| `team` | 团队定义 | `id, tenant_id, key, name, topology, spec jsonb, version` | `UNIQUE(tenant_id,key)` |
| `team_member` | 团队成员 | `team_id, agent_id, role, delegation, max_concurrency` | `PK(team_id,agent_id)` |
| `credential` | 凭据 | `id, tenant_id, name, type, ciphertext bytea, kms_key_id, fingerprint, rotation_at` | `(tenant_id,name)` |
| `mcp_server` | MCP 连接器 | `id, tenant_id, key, transport, endpoint, auth_type, secret_ref, risk_level, status, health` | `UNIQUE(tenant_id,key)` |
| `mcp_tool` | 工具快照 | `id, server_id, tenant_id, name, description, input_schema jsonb, risk_level, default_policy, enabled` | `UNIQUE(server_id,name)` |
| `tool_policy` | 工具策略 | `id, tenant_id, subject_type, subject_id, tool_ref, decision, constraints jsonb` | `(tenant_id, subject_type, subject_id)` |
| `channel_account` | 渠道账号 | `id, tenant_id, channel_type, key, name, app_id, secret_ref, config jsonb, status` | `UNIQUE(tenant_id,channel_type,key)` |
| `model_route` | 模型别名 | `id, tenant_id, alias, strategy, routes jsonb, limits jsonb, version, enabled` | `UNIQUE(tenant_id,alias)` |
| `quota_policy` | 配额 | `id, tenant_id, subject_type, subject_id, period, token_limit, request_limit, cost_limit, action` | `(tenant_id,subject_type,subject_id,period)` |
| `feature_flag` | 开关 | `key, tenant_id, enabled, config jsonb` | `PK(key,tenant_id)` |
| `app` / `app_version` / `app_deployment` / `app_trigger` | 应用扩展位 | 见 07 文档 |  |

### 4.2 `rt` 运行时

| 表 | 用途 | 关键列 | 索引/约束 |
| --- | --- | --- | --- |
| `session` | 会话 | `id, tenant_id, user_id, agent_id, agent_version_id, team_id, channel, title, status, state_version, last_active_at, metadata` | `(tenant_id,user_id,last_active_at)`；`(tenant_id,agent_id)` |
| `session_summary` | 滚动摘要 | `session_id, tenant_id, summary, token_count, covered_seq` | `PK(session_id)` |
| `run` | 执行 | `id, tenant_id, session_id, agent_version_id, status, input_ref, output_ref, token_in, token_out, cost, lease_owner, lease_until, attempt, idempotency_key, started_at, ended_at` | `(tenant_id,status,created_at)`；`UNIQUE(session_id,idempotency_key)` |
| `run_event` | 事件 | `id, run_id, tenant_id, seq, type, payload jsonb, created_at` | `UNIQUE(run_id,seq)`；按月分区 |
| `run_checkpoint` | 检查点 | `id, run_id, tenant_id, seq, state jsonb, state_ref, state_version` | `UNIQUE(run_id,seq)` |
| `run_input` | 执行中补充输入 | `id, run_id, tenant_id, content jsonb, status, created_at` | `(run_id,status)` |
| `approval` | 审批 | `id, tenant_id, run_id, tool_call_id, tool_ref, args_digest, risk_level, status, required_approvals, approver_roles, expires_at` | `(tenant_id,status,expires_at)` |
| `approval_decision` | 审批决策 | `id, approval_id, tenant_id, approver_id, decision, comment` | `UNIQUE(approval_id,approver_id)` |
| `tool_invocation` | 工具调用 | `id, tenant_id, run_id, step_key, tool_ref, args_digest, idempotency_key, status, result_ref, latency_ms, error_code` | `UNIQUE(run_id,step_key)`；`UNIQUE(idempotency_key)` |
| `memory_item` | 长期记忆 | `id, tenant_id, scope_type, scope_id, agent_id, content, embedding vector(1024), importance, source_run_id, expires_at` | `(tenant_id,scope_type,scope_id)` + HNSW |
| `artifact` | 产物 | `id, tenant_id, run_id, name, mime_type, size, object_key, checksum, expires_at` | `(tenant_id,run_id)` |
| `outbox` | 领域事件 | `id, aggregate_type, aggregate_id, tenant_id, event_type, payload jsonb, status, retry_count, next_retry_at` | `(status,next_retry_at)` |

### 4.3 `kb` 知识库

| 表 | 用途 | 关键列 |
| --- | --- | --- |
| `knowledge_base` | 知识库 | `id, tenant_id, key, name, embedding_model, chunk_config jsonb, acl_default jsonb, status` |
| `document` | 文档 | `id, tenant_id, kb_id, source_type, source_uri, title, version, checksum, status, acl jsonb, metadata jsonb` |
| `document_chunk` | 分块 | `id, tenant_id, kb_id, document_id, seq, content, token_count, acl jsonb, embedding vector(1024), tsv tsvector` |
| `ingestion_job` | 摄取任务 | `id, tenant_id, kb_id, document_id, status, error, attempt, started_at, ended_at` |

### 4.4 `ch` 渠道

| 表 | 用途 | 关键列 | 约束 |
| --- | --- | --- | --- |
| `channel_identity` | 身份映射 | `id, tenant_id, channel_account_id, external_user_id, union_id, user_id, bind_status, bound_at, metadata` | `UNIQUE(tenant_id,channel_account_id,external_user_id)` |
| `conversation_binding` | 会话映射 | `id, tenant_id, channel_account_id, external_conversation_id, conversation_type, session_id, agent_key` | `UNIQUE(tenant_id,channel_account_id,external_conversation_id,agent_key)` |
| `inbound_message` | 入站消息 | `id, tenant_id, channel_account_id, external_message_id, external_conversation_id, external_user_id, payload_ref, status, received_at` | `UNIQUE(tenant_id,channel_account_id,external_message_id)` |
| `outbound_message` | 出站消息 | `id, tenant_id, channel_account_id, external_conversation_id, reply_to, content_ref, status, retry_count, next_retry_at, sent_at, error` | `(status,next_retry_at)` |

### 4.5 `gw` 模型网关

| 表 | 用途 | 关键列 |
| --- | --- | --- |
| `usage_record` | 用量 | `id, request_id, tenant_id, agent_id, run_id, provider, model, input_tokens, output_tokens, cached_tokens, price_version, cost, currency, latency_ms, status, estimated, created_at` |
| `quota_counter` | 配额计数 | `tenant_id, subject_type, subject_id, period_key, used_tokens, used_requests, used_cost, version` |
| `model_price` | 价格表 | `id, provider, model, input_price, output_price, cached_input_price, currency, effective_from` |
| `provider_credential` | 供应商凭据 | `id, tenant_id, provider, ciphertext, kms_key_id, status, fingerprint` |
| `request_lease` | 预扣租约 | `request_id, tenant_id, reserved_tokens, expires_at` |

### 4.6 `audit`

见 [02-tenancy-iam-audit.md](./02-tenancy-iam-audit.md) 的 `audit.audit_log` 与 `audit.chain_head`。

## 5. 核心 DDL

### 5.1 租户与用户

```sql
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
```

### 5.2 Agent 与版本

```sql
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
```

`spec` 结构对应 03 文档的 YAML，转 JSON 存储；发布时同时写 `prompt_digest` 与对象存储快照引用，保证可复现。

> `cp.model_route` 的 `tenant_id` 非空：平台默认别名在租户创建时复制一份，避免 RLS 下出现「全局行」导致策略复杂化。

### 5.3 MCP 注册

```sql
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
```

### 5.4 会话、Run 与事件

```sql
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
```

`run_event` 按月分区，默认保留 30 天；归档任务将分区导出 Parquet 到对象存储后 detach。分区表的唯一索引必须包含 `created_at`，跨月 `seq` 唯一性由 Run 级状态机保证（同一 Run 不会跨月长期存活）。

### 5.5 审批与工具调用

```sql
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
```

### 5.6 知识库分块

```sql
CREATE TABLE kb.document_chunk (
    id           uuid PRIMARY KEY,
    tenant_id    uuid NOT NULL,
    kb_id        uuid NOT NULL,
    document_id  uuid NOT NULL,
    seq          int NOT NULL,
    content      text NOT NULL,
    token_count  int NOT NULL,
    acl          jsonb NOT NULL DEFAULT '{}'::jsonb,
    embedding    vector(1024),
    tsv          tsvector,
    created_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (document_id, seq)
);
CREATE INDEX ix_chunk_kb ON kb.document_chunk(tenant_id, kb_id);
CREATE INDEX ix_chunk_tsv ON kb.document_chunk USING gin(tsv);
CREATE INDEX ix_chunk_vec ON kb.document_chunk
    USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64);
```

> `embedding` 维度必须与所选 embedding 模型一致（示例为 1024）。更换模型时需要新增列或重建索引，不能混用不同维度的向量。

检索 SQL 必须同时带 `tenant_id` 与 ACL 条件，且 ACL 过滤在排序前完成：

```sql
SELECT id, document_id, content,
       1 - (embedding <=> :query_vec) AS score
FROM kb.document_chunk
WHERE tenant_id = :tenant_id
  AND kb_id = ANY(:kb_ids)
  AND (acl->>'classification' = 'public'
       OR acl->'deptIds' ?| :subject_depts
       OR acl->'userIds' ? :subject_id)
ORDER BY embedding <=> :query_vec
LIMIT :top_k;
```

> HNSW 在带过滤条件时可能降低召回率。P0 通过提高 `hnsw.ef_search`、按 ACL 预分区/预过滤、必要时回退到精确扫描来补偿；P1 视容量迁移到支持原生过滤的向量库。

### 5.7 用量

```sql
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
CREATE INDEX ix_usage_tenant_time ON gw.usage_record(tenant_id, created_at);
CREATE UNIQUE INDEX ux_usage_request ON gw.usage_record(request_id, created_at);
```

## 6. 索引、分区与保留

| 表 | 分区 | 热存 | 归档 |
| --- | --- | --- | --- |
| `audit.audit_log` | 按月 | 180 天 | 3 年（对象存储 WORM） |
| `gw.usage_record` | 按月 | 24 个月 | 36 个月（Parquet） |
| `rt.run_event` | 按月 | 30 天 | 180 天 |
| `ch.inbound_message` | 按月 | 30 天 | 90 天 |
| `rt.session` / `rt.run` | 不分区 | 长期 | 冷存储 P1 |
| `kb.document_chunk` | 按租户可选 | 长期 | 文档删除即清理 |

索引原则：

- 组合索引以 `tenant_id` 开头；RLS 会附加租户条件，避免全表扫描。
- 高频列表查询使用覆盖索引；时间序列表用 BRIN（`created_at`）。
- 部分索引用于队列/待办：`WHERE status IN (...)`。
- 向量索引按租户量级选择 HNSW 参数；大租户可独立分区表（P1）。

## 7. Redis 设计

| Key | 类型 | TTL | 用途 |
| --- | --- | --- | --- |
| `forge:{env}:t:{tid}:sess:{sid}:state` | string/json | 30m | 会话热状态缓存 |
| `forge:{env}:rt:runs` | stream | - | Run 队列（消费组 `workers`） |
| `forge:{env}:rt:events:{runId}` | stream | 1h | 实时事件分发（SSE 跨副本） |
| `forge:{env}:rt:lease:{runId}` | string | 30s | 租约心跳（可选，DB 为准） |
| `forge:{env}:gw:quota:{tid}:{period}` | hash | 周期末 | 配额计数 |
| `forge:{env}:gw:rl:{tid}:{alias}` | string | 窗口 | 令牌桶 |
| `forge:{env}:ch:dedupe:{acc}:{msgId}` | string | 10m | 回调去重 |
| `forge:{env}:ch:nonce:{acc}:{nonce}` | string | 10m | 重放保护 |
| `forge:{env}:auth:sess:{sid}` | hash | 8h | 控制台会话 |
| `forge:{env}:auth:revoke:{sid}` | string | 令牌剩余寿命 | 注销/禁用 |
| `forge:{env}:cfg:agent:{id}` | string/json | 30s | Agent 版本缓存 |
| `forge:{env}:lock:{resource}` | string | 30s | 分布式锁（短临界区） |

规则：所有 key 必带环境与租户前缀；Redis Cluster 使用 `{tid}` hash tag 保证同租户操作同槽；Redis 不作为唯一真相源。

## 8. 对象存储布局

```text
s3://forge-{env}/
  {tenantId}/
    prompts/{agentId}/{version}/system.md
    documents/{kbId}/{documentId}/{version}.pdf
    uploads/{yyyy}/{mm}/{uuid}/{filename}
    runs/{runId}/artifacts/{artifactId}/{filename}
    events/{yyyy}/{mm}/{runId}.parquet
    channel/{yyyy}/{mm}/{messageId}.json
    audit/{yyyy}/{mm}/{partition}.parquet
```

- 服务端加密默认开启；P1 支持租户独立 KMS 密钥。
- 预签名 URL TTL：下载 10 分钟，上传 15 分钟；URL 绑定对象键与操作。
- 生命周期：上传临时文件 7 天清理；产物按租户策略（默认 90 天）；归档转低频存储。

## 9. 事件协议

### 9.1 信封

```json
{
  "eventId": "evt_01J8Z...",
  "seq": 42,
  "runId": "run_01J8Z...",
  "sessionId": "ses_01J8Z...",
  "tenantId": "t_01J8Z1AA",
  "type": "tool.call.approval_required",
  "ts": "2026-12-15T10:00:00.123Z",
  "data": {},
  "traceId": "4bf92f3577b34da6",
  "schemaVersion": "1"
}
```

### 9.2 事件类型

| 类型 | data 关键字段 |
| --- | --- |
| `run.started` | `agentVersionId, teamId?` |
| `turn.started` | `turnIndex` |
| `text.delta` | `delta` |
| `text.done` | `text, citations[]` |
| `tool.call.started` | `toolCallId, toolRef, argsPreview` |
| `tool.call.approval_required` | `approvalId, toolRef, argsPreview, expiresAt, riskLevel` |
| `tool.call.completed` | `toolCallId, status, elapsedMs, resultPreview?` |
| `subagent.started` / `subagent.completed` | `taskId, agentRef, status` |
| `artifact.created` | `artifactId, name, mimeType, size, downloadUrl` |
| `run.waiting` | `reason: approval/input` |
| `run.completed` | `status, output, citations[], usage{inputTokens,outputTokens,cost}` |
| `run.failed` | `code, message, retryable` |
| `heartbeat` | `ts` |

### 9.3 SSE 格式

```text
id: 42
event: text.delta
data: {"eventId":"evt_...","seq":42,"runId":"run_...","type":"text.delta","data":{"delta":"退款"}}

```

- `event:` 与 `data.type` 保持一致，方便浏览器 `EventSource` 监听。
- 心跳每 15s 一条注释帧 `: ping`，避免代理断连。
- 服务端单连接最长 30 分钟，到期发送 `event: reconnect` 并关闭；客户端重新订阅。
- 断线重连：浏览器自动带 `Last-Event-ID`，服务端从 `seq+1` 回放；超过保留期返回 `EVENT_HISTORY_EXPIRED`。

## 10. API 通用约定

### 10.1 认证与头部

| 头部 | 说明 |
| --- | --- |
| `Authorization: Bearer <token>` | 用户 JWT 或 API Key |
| `X-Request-Id` | 客户端请求 ID；缺省由网关生成 |
| `traceparent` | W3C Trace Context，全链路透传 |
| `Idempotency-Key` | 所有创建型 POST 建议携带，24 小时内去重 |
| `X-Forge-Tenant` | 仅内部服务调用，且必须配合服务令牌 |
| `Accept: text/event-stream` | 流式接口 |

### 10.2 错误模型（RFC 9457）

```json
{
  "type": "https://forge.example.com/errors/quota-exceeded",
  "title": "Quota exceeded",
  "status": 429,
  "code": "TENANT_TOKEN_BUDGET_EXCEEDED",
  "detail": "租户日 token 配额已用尽，将于 2026-12-16T00:00:00Z 重置",
  "instance": "/api/v1/sessions/ses_01J8Z/messages",
  "traceId": "4bf92f3577b34da6",
  "errors": []
}
```

约定：`code` 稳定可编程；`detail` 面向用户可本地化；不返回堆栈、SQL、内部地址。

### 10.3 分页、过滤与排序

```http
GET /api/v1/agents?pageSize=50&pageToken=eyJpZCI6...&sort=-updatedAt&status=active
```

```json
{
  "items": [],
  "nextPageToken": "eyJpZCI6...",
  "total": 128
}
```

- `pageSize` 默认 20，最大 100；游标分页，禁止深 offset。
- 排序字段白名单；过滤参数显式定义，未知参数返回 400。

### 10.4 版本与兼容

- URI 版本 `/api/v1`；新增字段向后兼容，客户端必须忽略未知字段。
- 破坏性变更升 `/api/v2`，v1 至少保留两个 minor 周期，并返回 `Deprecation`/`Sunset` 头。
- 事件 `schemaVersion` 独立演进，消费者按版本解析。

### 10.5 限流响应头

```http
X-RateLimit-Limit: 600
X-RateLimit-Remaining: 0
X-RateLimit-Reset: 1766000000
Retry-After: 30
```

## 11. API 目录

### 11.1 控制面 `forge-api`

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/api/v1/me` | 当前用户、租户、角色、权限 |
| `POST` | `/api/v1/auth/login` / `callback` / `refresh` / `logout` | SSO 与会话 |
| `GET/POST` | `/api/v1/tenants` | 租户列表/创建（平台管理员） |
| `GET/PATCH` | `/api/v1/tenants/{id}` | 租户详情/更新 |
| `GET/POST` | `/api/v1/members` | 成员列表/邀请 |
| `POST` | `/api/v1/members/{id}:disable` | 停用成员 |
| `GET/POST` | `/api/v1/roles` / `/api/v1/role-bindings` | 角色与授权 |
| `GET/POST` | `/api/v1/agents` | Agent 列表/创建 |
| `GET/PATCH/DELETE` | `/api/v1/agents/{id}` | Agent 详情/更新/删除 |
| `GET/POST` | `/api/v1/agents/{id}/versions` | 版本列表/创建草稿 |
| `POST` | `/api/v1/agents/{id}/versions/{v}:publish` | 发布版本 |
| `POST` | `/api/v1/agents/{id}:debug-run` | 调试运行（不计量） |
| `GET/POST` | `/api/v1/teams` | 团队 |
| `GET/POST` | `/api/v1/mcp-servers` | MCP 注册 |
| `POST` | `/api/v1/mcp-servers/{id}:discover` / `:test` | 发现工具/连通性测试 |
| `POST` | `/api/v1/mcp-servers/{id}:publish` / `:disable` | 发布/停用 |
| `GET/PATCH` | `/api/v1/mcp-tools/{id}` | 工具配置 |
| `GET/POST` | `/api/v1/tool-policies` | 工具策略 |
| `GET/POST` | `/api/v1/channel-accounts` | 渠道账号 |
| `POST` | `/api/v1/channel-accounts/{id}:test` | 发送测试消息 |
| `GET/POST` | `/api/v1/model-routes` / `/api/v1/model-prices` | 模型路由与价格 |
| `GET/POST` | `/api/v1/quotas` | 配额 |
| `GET` | `/api/v1/usage` | 用量与成本 |
| `GET` | `/api/v1/audit-logs` | 审计查询 |
| `POST` | `/api/v1/audit-logs:export` | 审计导出 |
| `GET/POST` | `/api/v1/apps`、`/deployments` | 应用扩展位（501） |

### 11.2 运行时 `forge-runtime`

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `POST` | `/api/v1/sessions` | 创建会话 |
| `GET` | `/api/v1/sessions` | 我的会话列表 |
| `GET/PATCH/DELETE` | `/api/v1/sessions/{id}` | 会话详情/改名/删除 |
| `POST` | `/api/v1/sessions/{id}/messages` | 发送消息（可 SSE 流式） |
| `GET` | `/api/v1/sessions/{id}/messages` | 历史消息（游标） |
| `GET` | `/api/v1/runs/{id}` | Run 详情 |
| `GET` | `/api/v1/runs/{id}/events` | 事件回放/订阅（SSE） |
| `POST` | `/api/v1/runs/{id}:cancel` | 取消 |
| `POST` | `/api/v1/runs/{id}/inputs` | 运行中补充输入 |
| `GET` | `/api/v1/runs/{id}/artifacts` | 产物列表 |
| `GET` | `/api/v1/approvals` | 待我审批 |
| `POST` | `/api/v1/approvals/{id}/decision` | 批准/拒绝 |
| `GET/POST` | `/api/v1/knowledge-bases` | 知识库 |
| `POST` | `/api/v1/documents` | 上传/登记文档 |
| `POST` | `/api/v1/documents/{id}:reindex` | 重建索引 |
| `POST` | `/api/v1/knowledge-bases/{id}:query` | 检索调试 |
| `GET` | `/api/v1/memories` | 记忆查询（按用户/Agent） |
| `DELETE` | `/api/v1/memories/{id}` | 删除记忆 |

### 11.3 渠道 `forge-channel-gateway`

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `POST` | `/channels/feishu/{accountKey}/events` | 飞书事件回调 |
| `POST` | `/channels/wecom/{accountKey}/events` | 企业微信回调 |
| `POST` | `/channels/wechat/{accountKey}/events` | 微信回调（可选） |
| `GET` | `/api/v1/channel-identities` | 身份绑定查询 |
| `POST` | `/api/v1/channel-identities/{id}:bind` | 手动确认绑定 |
| `GET` | `/channels/health` | 健康检查 |

### 11.4 内部 API

| 方法 | 路径 | 调用方 | 说明 |
| --- | --- | --- | --- |
| `GET` | `/internal/v1/agent-versions/{id}` | runtime | 获取已发布版本与工具绑定 |
| `GET` | `/internal/v1/tool-bindings?agentVersionId=` | runtime | 工具定义、策略、凭据引用 |
| `POST` | `/internal/v1/credentials/{id}:lease` | runtime/channel | 短期凭据租约（≤60s，审计） |
| `GET` | `/internal/v1/channel-accounts/{key}` | channel | 渠道配置（不含密钥） |
| `GET` | `/internal/v1/model-routes?tenantId=` | gateway | 模型别名与路由配置（30s 缓存） |
| `GET` | `/internal/v1/usage?tenantId&from&to` | api/console | 模型用量与成本汇总（gateway） |
| `POST` | `/internal/v1/provider-credentials/{id}:validate` | api | 供应商凭据有效性校验（gateway） |
| `GET` | `/internal/v1/tenants/{id}/limits` | runtime/gateway | 配额与限额 |
| `POST` | `/internal/v1/audit/events` | 所有服务 | 批量审计写入 |
| `POST` | `/internal/v1/approvals/{id}:callback` | api → runtime | 审批结果回调 |

## 12. 关键接口示例

### 12.1 创建会话

```http
POST /api/v1/sessions
Authorization: Bearer <jwt>
Content-Type: application/json
Idempotency-Key: 7f2c...

{
  "agentKey": "cs-assistant",
  "agentVersion": "latest",
  "channel": "web",
  "title": "退款政策咨询"
}
```

```http
HTTP/1.1 201 Created

{
  "sessionId": "ses_01J8Z9QQ",
  "agentId": "agt_01J8Z1",
  "agentVersionId": "av_01J8Z3",
  "channel": "web",
  "status": "active",
  "createdAt": "2026-12-15T10:00:00Z"
}
```

### 12.2 发送消息并流式接收

```http
POST /api/v1/sessions/ses_01J8Z9QQ/messages
Authorization: Bearer <jwt>
Accept: text/event-stream
Idempotency-Key: 91ab...

{
  "content": [{ "type": "text", "text": "退款政策是什么？" }],
  "stream": true
}
```

```text
HTTP/1.1 200 OK
Content-Type: text/event-stream
Cache-Control: no-cache
X-Accel-Buffering: no

id: 1
event: run.started
data: {"runId":"run_01J8Z9R","seq":1,"type":"run.started","data":{"agentVersionId":"av_01J8Z3"}}

id: 2
event: text.delta
data: {"runId":"run_01J8Z9R","seq":2,"type":"text.delta","data":{"delta":"根据"}}

id: 9
event: tool.call.approval_required
data: {"runId":"run_01J8Z9R","seq":9,"type":"tool.call.approval_required","data":{"approvalId":"apr_01J8Z","toolRef":"mcp.crm.create_ticket","riskLevel":"high","expiresAt":"2026-12-15T10:30:00Z"}}

id: 42
event: run.completed
data: {"runId":"run_01J8Z9R","seq":42,"type":"run.completed","data":{"status":"succeeded","citations":[{"title":"退款政策 v3","url":"https://..."}],"usage":{"inputTokens":1820,"outputTokens":436,"cost":0.0126}}}
```

### 12.3 审批

```http
POST /api/v1/approvals/apr_01J8Z/decision
Authorization: Bearer <operator-jwt>

{ "decision": "APPROVE", "comment": "客户信息已核实" }
```

```json
{ "approvalId": "apr_01J8Z", "status": "approved", "runId": "run_01J8Z9R", "decidedAt": "2026-12-15T10:05:00Z" }
```

### 12.4 内部配置获取

```http
GET /internal/v1/agent-versions/av_01J8Z3
Authorization: Bearer <service-jwt aud=forge-api>
X-Forge-Tenant: t_01J8Z1AA
```

```json
{
  "id": "av_01J8Z3",
  "agentId": "agt_01J8Z1",
  "version": 3,
  "spec": { "model": { "alias": "forge-standard" }, "tools": [], "limits": {} },
  "promptRef": "s3://forge-prod/t_.../prompts/agt_.../3/system.md",
  "toolBindings": [
    { "toolRef": "mcp.crm.create_ticket", "decision": "approval", "credentialRef": "cred_01J8Z", "riskLevel": "high" }
  ],
  "publishedAt": "2026-12-14T09:00:00Z"
}
```

### 12.5 凭据租约

```http
POST /internal/v1/credentials/cred_01J8Z:lease
Authorization: Bearer <service-jwt aud=forge-api>
X-Forge-Tenant: t_01J8Z1AA

{ "purpose": "tool_invoke", "runId": "run_01J8Z9R", "toolRef": "mcp.crm.create_ticket" }
```

```json
{
  "leaseId": "lease_01J8Z",
  "expiresAt": "2026-12-15T10:06:00Z",
  "type": "oauth2_access_token",
  "material": "eyJhbGciOi..."
}
```

租约一次性、短期、绑定 Run 与工具；明文不落日志，租约签发写审计。

## 13. 兼容性与演进

- **数据库**：Flyway `expand → migrate → contract`；先加可空列/新表，双写或回填，再切读，最后删旧列。
- **API**：新增字段不升版本；删除/改语义升 `v2`；事件用 `schemaVersion`。
- **事件回放**：旧事件保留原 schema，消费者必须兼容至少两个版本。
- **枚举扩展**：新增值前先让消费者兼容未知值（default 分支），避免上线顺序问题。
- **删除语义**：软删资源保留 30 天；级联删除通过异步任务，先删引用再删主体，避免外键阻塞。

## 14. 待确认

- 是否有跨租户运营分析需求（影响 `forge_platform` 与只读副本设计）。
- 审计与用量是否需要交付给客户自有 SIEM（影响导出格式与推送方式）。
- 知识库单租户最大文档量/chunk 数（影响 pgvector 分区与迁移阈值）。
- 是否需要国产数据库/信创适配（会显著影响 RLS、pgvector、JSONB 方案）。

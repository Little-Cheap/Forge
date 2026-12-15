# 02 多租户、权限与审计

## 1. 租户模型

租户（Tenant）是计费、配额、数据隔离与合规的最小边界。一个租户下包含用户、部门、角色、Agent、知识库、MCP 连接器、渠道账号与应用。

| 字段 | 说明 |
| --- | --- |
| `id` | ULID，全局唯一 |
| `code` | 租户短码，用于域名/渠道路由，全局唯一 |
| `name` | 企业名称 |
| `status` | `active` / `suspended` / `deleted`（软删，保留审计） |
| `isolation_level` | `L0` 共享 / `L1` 独立 schema 或独立库 / `L2` 独立集群 |
| `region` | 数据驻留地域，P0 单区域 |
| `plan` | 套餐，决定默认配额与可用模型 |
| `idp_config_id` | 绑定的企业 IdP |

### 1.1 隔离等级

| 等级 | 数据 | 计算 | 适用 | P0 |
| --- | --- | --- | --- | --- |
| L0 | 共享 PostgreSQL，`tenant_id` + RLS；对象存储按前缀；Redis 按前缀 | 共享运行时，配额隔离 | 绝大多数 SaaS 租户 | 默认 |
| L1 | 独立 schema 或独立数据库；独立 KMS 密钥 | 共享集群，独立 namespace | 金融/大型客户 | P1 |
| L2 | 独立集群/独立部署 | 独立集群 | 强合规/私有化 | P2 |

> 隔离等级是租户属性，不改变 API 与数据模型；L1/L2 通过部署参数与连接路由实现，业务代码不感知。

### 1.2 租户生命周期

- 创建：平台管理员创建租户 → 初始化默认角色/配额/内置 Agent 模板 → 生成租户 KMS 数据密钥（P1）→ 邀请首位 owner。
- 暂停：拒绝新 Run、停止渠道回调、保留只读与导出；运行中的 Run 允许完成或取消。
- 删除：软删 + 30 天冷静期；到期后异步清理对象存储、向量、会话与凭据；审计与用量按法规保留。

## 2. 隔离实现

租户隔离必须覆盖 7 个面，任何一面缺失都视为越权漏洞。

| 面 | 机制 |
| --- | --- |
| 请求上下文 | JWT `tid` → `TenantContext`；内部调用使用受签名的 `X-Forge-Tenant`，且仅接受服务令牌 |
| 关系数据 | 所有租户表含 `tenant_id`，PostgreSQL RLS 强制过滤；DB 角色无 `BYPASSRLS` |
| 缓存 | Redis key 前缀 `forge:{env}:t:{tenantId}:...`；禁止无租户键的共享缓存 |
| 对象存储 | Key 前缀 `/{tenantId}/{category}/{yyyy}/{mm}/{id}`；预签名 URL 绑定租户与过期时间 |
| 向量检索 | `kb.document_chunk.tenant_id` 强制过滤，且在排序前过滤（不能先召回再过滤） |
| 沙箱 | 每租户独立 ServiceAccount、资源配额、NetworkPolicy；Pod 标签含 tenantId |
| 计量与审计 | 所有用量/审计事件必须带 `tenant_id`，缺失则拒绝写入并告警 |

> 例外：`cp.tenant` 以 `id` 作为租户标识，RLS 策略为 `id = current_setting('forge.tenant_id')::uuid`；`cp.permission`、`cp.model_price` 等全局系统表不启用 RLS，只允许平台角色写入。除这些表外，含租户数据的表一律要求 `tenant_id` + RLS。

### 2.1 租户上下文

```java
public record TenantContext(
        String tenantId,
        String userId,
        String sessionId,
        Set<String> roles,
        Set<String> scopes,
        IsolationLevel isolationLevel,
        String traceId) {}
```

传播规则：

1. HTTP 入口从 JWT 解析，写入 `TenantContextHolder`（ThreadLocal）与 Reactor Context。
2. 异步/线程池必须用 `TenantContext.wrap(Runnable)` 装饰；禁止裸 `CompletableFuture` 跨租户执行。
3. 队列消息体必须包含 `tenantId`；消费者启动时校验与消息头一致，不一致直接拒绝。
4. 定时任务按租户分片执行，每次执行显式设置上下文。
5. 沙箱进程通过环境变量与短期令牌接收租户身份，不信任入参。

**失败关闭**：任何环节取不到 `tenantId` 时，抛 `TenantContextMissingException`，返回 500 并告警，禁止降级为「查全表」。

### 2.2 PostgreSQL RLS

```sql
-- 以 cp.agent 为例
ALTER TABLE cp.agent ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.agent FORCE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON cp.agent
    USING (tenant_id = current_setting('forge.tenant_id', true)::uuid)
    WITH CHECK (tenant_id = current_setting('forge.tenant_id', true)::uuid);

-- 应用连接角色
CREATE ROLE forge_app LOGIN PASSWORD '...' NOBYPASSRLS;
GRANT USAGE ON SCHEMA cp TO forge_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA cp TO forge_app;
```

事务内设置上下文：

```sql
BEGIN;
SELECT set_config('forge.tenant_id', '01J8Z...', true); -- true = 仅当前事务
-- 业务 SQL
COMMIT;
```

实现约束：

- 使用 `SET LOCAL`/`set_config(..., true)`，禁止 `SET`（会污染连接池中的下一个请求）。
- HikariCP 连接归还前重置会话变量（执行 `RESET forge.tenant_id`，或只使用事务级 `set_config(..., true)`），防止上下文泄漏；禁止使用会话级 `SET`。
- 使用事务级连接池模式（PgBouncer transaction pooling）时，必须确保 `set_config` 与业务 SQL 在同一事务；P0 建议直连或 session pooling。
- 平台级跨租户查询（运营后台、对账）使用独立 `forge_platform` 角色（`BYPASSRLS`），仅允许通过审计化的内部接口调用，禁止在业务代码中使用。
- 所有新表由 Flyway 迁移统一创建策略；CI 校验「含 `tenant_id` 的表必须启用 RLS」。

### 2.3 越权防护测试矩阵

| 场景 | 期望 |
| --- | --- |
| 租户 A 用户带租户 B 的资源 ID 访问 | 404（不泄露存在性） |
| 租户 A 令牌调用内部接口并伪造 `X-Forge-Tenant` | 401/403 |
| 连接池复用后未重置上下文 | 查询结果为空或报错，绝不返回上一租户数据 |
| Worker 消费到无 `tenant_id` 的消息 | 拒绝并进死信队列 |
| 预签名 URL 被换租户路径 | 签名失效 |
| SSE 订阅他人 runId | 403 |
| API Key 越权 scope | 403 |
| 审计查询跨租户 | 403 |

上述矩阵必须作为集成测试固定用例，每次发布执行。

## 3. 权限模型：RBAC + ABAC

### 3.1 主体与资源

| 主体 | 说明 |
| --- | --- |
| `platform_admin` | 平台运营，跨租户，仅通过运营后台，强制 MFA 与双人审批高危操作 |
| `tenant_user` | 租户内用户，来自 SSO 或邀请 |
| `service_account` | 租户级 API Key，用于企业系统集成 |
| `agent` | Agent 作为主体调用工具时，继承「代表用户 + Agent 授权」的交集 |

| 资源 | 动作 |
| --- | --- |
| `agent` / `agent_version` | `read` `write` `publish` `run` `delete` |
| `team` | `read` `write` `run` |
| `knowledge_base` / `document` | `read` `write` `query` `delete` |
| `mcp_server` / `tool` | `read` `write` `approve` `invoke` |
| `channel_account` | `read` `write` `bind` |
| `member` / `role_binding` | `read` `manage` |
| `model_route` / `quota` | `read` `write` |
| `audit_log` / `usage` | `read` `export` |
| `app` / `deployment`（P1） | `read` `write` `deploy` `rollback` |

### 3.2 内置角色

| 角色 | 典型权限 |
| --- | --- |
| `tenant_owner` | 租户全部权限，含成员与配额；不可查看平台审计 |
| `tenant_admin` | 除删除租户、转移所有权外的管理权限 |
| `agent_developer` | Agent/Team 读写、发布、调试运行；KB 只读 |
| `knowledge_manager` | KB/文档读写、摄取与重建索引；Agent 只读 |
| `tool_admin` | MCP 注册、工具策略、凭据轮换；不可执行生产写工具 |
| `channel_admin` | 渠道账号配置、身份绑定、会话排障 |
| `operator` | 查看运行、会话、用量，处理人工接管；不可改配置 |
| `auditor` | 只读审计与用量，可导出；不可看会话正文 |
| `member` | 使用被授权的 Agent，管理自己的会话 |

角色是权限的集合，租户可复制内置角色自定义（P1），但不可提升到平台级。

### 3.3 ABAC 属性

| 属性 | 来源 | 用途 |
| --- | --- | --- |
| `subject.departments` | IdP 组映射 / 用户资料 | 部门数据范围 |
| `subject.clearance` | 管理员设置 | 密级访问 |
| `subject.tenantId` | JWT | 租户边界 |
| `resource.ownerId` / `ownerDept` | 资源元数据 | 归属判断 |
| `resource.classification` | `public` / `internal` / `confidential` | 文档与 Agent 密级 |
| `resource.aclUserIds` / `aclDeptIds` | 资源 ACL | 显式授权 |
| `environment` | `dev` / `staging` / `prod` | 生产写操作加严 |
| `riskLevel` | 工具风险等级 | 高风险强制审批 |

### 3.4 策略与评估

策略以版本化 JSON 存储，示例：

```json
{
  "id": "kb-doc-read",
  "version": 3,
  "effect": "allow",
  "resource": "document",
  "action": "read",
  "condition": {
    "all": [
      { "eq": ["$subject.tenantId", "$resource.tenantId"] },
      {
        "any": [
          { "eq": ["$resource.classification", "public"] },
          { "containsAny": ["$subject.departments", "$resource.aclDeptIds"] },
          { "contains": ["$resource.aclUserIds", "$subject.id"] },
          { "eq": ["$subject.clearance", "confidential"] }
        ]
      }
    ]
  }
}
```

评估顺序：

```mermaid
flowchart TD
    A["请求: subject, action, resource, env"] --> B{"平台级 deny?"}
    B -- 是 --> Z["拒绝 + 审计"]
    B -- 否 --> C{"租户级 RBAC 是否含该权限?"}
    C -- 否 --> Z
    C -- 是 --> D{"ABAC 条件满足?"}
    D -- 否 --> Z
    D -- 是 --> E{"是否高风险写操作?"}
    E -- 是 --> F["要求审批 / 二次认证"]
    E -- 否 --> G["允许 + 审计"]
    F --> G
```

规则：

- **deny-overrides**，默认拒绝；无匹配策略即拒绝。
- 决策结果缓存 60s，键为 `subjectId + action + resourceId + attrsHash`；资源 ACL 变更时主动失效。
- 每次拒绝必须记录 `reason` 与命中策略 ID，便于排障与合规。
- 评估在 `forge-api` 提供 SDK，运行时本地执行同一套规则（策略包下发 + 版本号），避免每步 RPC。

## 4. SSO 与身份

### 4.1 协议与流程

| 能力 | P0 | 说明 |
| --- | --- | --- |
| OIDC Authorization Code + PKCE | 是 | 主路径，支持租户级 issuer/client |
| SAML 2.0 | 是（经 Keycloak） | Keycloak identity brokering |
| LDAP/AD | 是（经 Keycloak） | 仅认证，组同步 P1 |
| SCIM 2.0 | P1 | 用户/组自动开通与离职停用 |
| 多因素认证 | 跟随 IdP；本地 break-glass 强制 MFA | 平台不重复实现 MFA |
| 租户发现 | 邮箱域名 → 租户；或子域名 `acme.forge.example.com` | 避免用户手填租户 |

登录流程：

```mermaid
sequenceDiagram
    participant U as 浏览器
    participant API as forge-api
    participant IdP as 企业 IdP
    U->>API: GET /api/v1/auth/login?tenant=acme
    API->>API: 解析租户 IdP 配置，生成 state/nonce/PKCE
    API-->>U: 302 到 IdP
    U->>IdP: 认证
    IdP-->>U: 302 callback(code)
    U->>API: GET /api/v1/auth/callback?code&state
    API->>IdP: 换取 ID Token / UserInfo（校验签名、iss、aud、nonce）
    API->>API: JIT 创建/更新用户，绑定角色
    API-->>U: 设置 HttpOnly 会话 Cookie + 返回短期 access token
```

### 4.2 令牌设计

- 控制台使用 `HttpOnly + Secure + SameSite=Lax` 会话 Cookie，服务端存会话（Redis），便于即时吊销。
- API 使用短期 JWT（15 分钟）+ 刷新令牌（8 小时，旋转，复用检测）。
- JWT 声明：

```json
{
  "iss": "https://forge.example.com",
  "sub": "u_01J8Z3K4",
  "tid": "t_01J8Z1AA",
  "sid": "s_01J8Z9QQ",
  "roles": ["agent_developer"],
  "scope": "agent:read agent:run kb:query",
  "amr": ["pwd", "mfa"],
  "exp": 1766000000
}
```

- 禁止把权限明细放进 JWT（角色变更需即时生效）；JWT 只带角色与 scope，细粒度权限实时查缓存。
- 注销/禁用用户：删除 Redis 会话 + 将 `sid` 加入吊销列表（TTL 等于令牌剩余寿命）。

### 4.3 API Key 与服务账号

- 格式 `forge_sk_{env}_{keyId}_{secret}`；数据库只存 `Argon2id(secret)` 与 `keyId`，支持轮换与双密钥并存。
- 绑定租户、scope、IP 白名单、过期时间、调用配额；`last_used_at` 异步更新。
- 高危 scope（`tool:invoke` 写操作、`audit:export`）需租户管理员二次确认。

### 4.4 服务间认证

- 内部 JWT：RS256，`iss=forge-internal`，`aud` 为具体服务名，TTL 5 分钟，由 KMS 托管私钥。
- NetworkPolicy 限制调用来源；P1 引入 mTLS（Service Mesh 或 cert-manager）。
- 内部接口不接受用户令牌直接透传；必须携带「调用方服务 + 代表用户」双身份，审计记录两者。

## 5. 审计日志

### 5.1 设计目标

- **完整**：认证、授权、配置变更、数据访问、工具调用、审批、导出、管理操作全覆盖。
- **不可篡改**：应用角色无 UPDATE/DELETE 权限，哈希链校验。
- **可查询**：按租户、主体、动作、资源、时间检索；支持导出给 SIEM。
- **不泄露正文**：审计存摘要与元数据，不存提示词/模型输出全文。

### 5.2 表结构

```sql
CREATE TABLE audit.audit_log (
    id              uuid NOT NULL,
    tenant_id       uuid NOT NULL,
    seq             bigint NOT NULL,
    occurred_at     timestamptz NOT NULL,
    actor_type      text NOT NULL,        -- user / service / system / agent
    actor_id        text NOT NULL,
    actor_name      text,
    on_behalf_of    text,                 -- 服务代用户操作时的用户 ID
    action          text NOT NULL,        -- agent.publish / tool.invoke / auth.login
    resource_type   text NOT NULL,
    resource_id     text,
    result          text NOT NULL,        -- success / denied / error
    reason          text,
    ip              inet,
    user_agent      text,
    request_id      text,
    trace_id        text,
    before_digest   text,
    after_digest    text,
    detail          jsonb NOT NULL DEFAULT '{}'::jsonb,
    prev_hash       text NOT NULL,
    hash            text NOT NULL,
    PRIMARY KEY (id, occurred_at),
    UNIQUE (tenant_id, occurred_at, seq)
) PARTITION BY RANGE (occurred_at);

CREATE TABLE audit.audit_log_2026_12 PARTITION OF audit.audit_log
    FOR VALUES FROM ('2026-12-01') TO ('2027-01-01');

CREATE TABLE audit.chain_head (
    tenant_id   uuid PRIMARY KEY,
    last_seq    bigint NOT NULL DEFAULT 0,
    last_hash   text NOT NULL DEFAULT '',
    updated_at  timestamptz NOT NULL DEFAULT now()
);
```

> 分区表的唯一约束必须包含分区键 `occurred_at`，因此 `seq` 的租户内全局唯一由 `audit.chain_head` 的行锁与自增保证，数据库唯一约束只做同月兜底。

哈希链：

```text
hash = SHA-256(prev_hash || canonical_json(tenant_id, seq, occurred_at, actor, action, resource, result, detail))
```

- 每租户维护 `audit.chain_head(tenant_id, last_seq, last_hash)`，写入时 `SELECT ... FOR UPDATE` 串行化该租户的审计追加。
- 批量写入按租户分组，单批 ≤ 200 条；失败进入 Outbox 重试，禁止丢弃。
- 每日校验任务按租户验证哈希链完整性，断链立即告警并冻结导出。

### 5.3 审计事件分类

| 类别 | 示例 |
| --- | --- |
| 认证 | `auth.login` `auth.failed` `auth.logout` `auth.token.refresh` |
| 租户与成员 | `tenant.create` `member.invite` `member.role.bind` `member.disable` |
| Agent | `agent.create` `agent.version.publish` `agent.delete` `agent.run` |
| 知识库 | `kb.create` `document.upload` `document.delete` `kb.query`（仅记录命中数，不记录问题正文） |
| MCP/工具 | `mcp.server.register` `mcp.tool.policy.update` `tool.invoke` `tool.credential.rotate` |
| 审批 | `approval.request` `approval.approve` `approval.reject` `approval.expire` |
| 渠道 | `channel.account.create` `channel.identity.bind` `channel.message.send_failed` |
| 模型与配额 | `model.route.update` `quota.update` `quota.exceeded` |
| 数据导出 | `audit.export` `usage.export` `session.export` |

### 5.4 留存与访问

| 项 | P0 策略 |
| --- | --- |
| 在线留存 | 180 天（可租户配置 90–365 天） |
| 归档 | 3 年，Parquet/JSONL 压缩后存对象存储，开启版本化与对象锁（WORM） |
| 查询权限 | `auditor` / `tenant_owner`；平台审计仅 `platform_admin` + 双人审批 |
| 导出 | 异步任务，生成带水印与过期时间的下载链接；导出行为本身被审计 |
| 敏感字段 | `detail` 中手机号/邮箱做掩码；禁止写令牌、密钥、完整提示词 |

## 6. 安全基线

- 密码/密钥：Argon2id 存储 API Key；AES-256-GCM 信封加密存储渠道与 MCP 凭据；主密钥在 KMS，P0 可用云 KMS，P1 支持 Vault。
- 传输：外部 TLS 1.2+，内部 P0 明文但限制 NetworkPolicy，P1 mTLS。
- 会话：Cookie `HttpOnly/Secure/SameSite=Lax`；CSRF 双提交令牌；SSE 使用一次性 ticket 避免令牌进 URL。
- 输入：所有 ID 做 ULID 校验；SQL 全部参数化；文件上传做类型嗅探、大小限制、病毒扫描（P1）。
- 输出：错误信息不回显堆栈与内部路径；跨租户资源统一返回 404。
- 依赖：镜像与依赖每日扫描；Critical 漏洞 7 天内修复。

## 7. 风险与待确认

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| RLS 上下文丢失导致越权 | 极高 | 框架强制 + 专项测试 + 生产慢查询/异常审计 |
| `BYPASSRLS` 运维通道滥用 | 高 | 双人审批、临时令牌、全程审计、自动过期 |
| IdP 属性映射错误导致权限扩大 | 高 | 映射规则版本化 + 预览 + 灰度；默认最小权限 |
| 审计写入成为瓶颈 | 中 | 批量 + 分区 + 异步；P1 引入独立审计存储 |
| 渠道身份被冒用 | 高 | 签名校验 + 绑定验证 + 异常登录告警 |

**待确认**：等保级别与审计留存年限；是否要求国密算法；是否允许平台运维跨租户查看数据（影响 `BYPASSRLS` 设计）。

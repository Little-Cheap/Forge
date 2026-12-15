# 07 应用构建与一键部署（P0 扩展位）

## 1. 定位与 P0 边界

**目标形态**：业务人员在平台内把「Agent + 页面 + 权限 + 触发器」组装成应用，一键发布为可访问的独立站点/入口，支持版本、灰度与回滚。

**P0 只做三件事**：

1. 冻结应用模型（`App` / `AppVersion` / `Page` / `Trigger`）与 DDL（迁移脚本放 P1，不随 P0 发布执行）。
2. 冻结 REST 契约与 Java SPI，保证 P1 实现时不改核心。
3. 控制台保留入口但默认关闭（Feature Flag），接口返回 `501 FEATURE_NOT_ENABLED`。

**P0 不做**：页面 DSL 渲染器、应用构建流水线、应用运行时、K8s 下发、一键部署、回滚执行。任何「先做个简易版」的诉求都推到 P1，避免把多租户应用托管的安全问题带进 P0。

## 2. 应用模型

```mermaid
erDiagram
    APP ||--o{ APP_VERSION : has
    APP_VERSION ||--o{ APP_PAGE : contains
    APP_VERSION ||--o{ APP_TRIGGER : declares
    APP_VERSION ||--o{ APP_DEPLOYMENT : deploys
    APP ||--o{ APP_PERMISSION : grants
```

| 对象 | 说明 |
| --- | --- |
| `App` | 应用身份：key、名称、所属租户、负责人、状态 |
| `AppVersion` | 不可变版本：Agent 引用、页面定义、权限、触发器、资源规格、构建产物摘要 |
| `AppPage` | 页面：类型（chat/dashboard/form/knowledge）、布局、数据源、可见角色 |
| `AppTrigger` | 触发器：Webhook、定时、渠道、平台事件 |
| `AppDeployment` | 部署记录：环境、版本、单元标识、状态、健康检查、回滚指针 |
| `AppPermission` | 应用级权限：哪些角色/部门可访问，是否允许匿名 |

### 2.1 版本定义

```yaml
apiVersion: forge/v1
kind: App
metadata:
  key: sales-copilot
  name: 销售助手
spec:
  agents:
    - ref: sales-agent
      version: 3
  pages:
    - key: chat
      type: chat
      title: 销售问答
      config:
        welcome: 你好，我可以帮你查客户与产品资料
        suggestedQuestions: [本周跟进客户, 生成拜访纪要]
        agentRef: sales-agent
    - key: pipeline
      type: dashboard
      title: 商机看板
      config:
        dataSourceRef: ds_crm_readonly
        widgets:
          - { type: funnel, metric: opportunity_stage }
          - { type: table, metric: top_accounts }
  permissions:
    visibility: tenant
    roles: [sales_rep, sales_manager]
    allowAnonymous: false
  triggers:
    - type: webhook
      key: lead-created
      auth: hmac
    - type: schedule
      key: weekly-digest
      cron: "0 9 * * 1"
      timezone: Asia/Shanghai
    - type: channel
      ref: feishu:sales-bot
  resources:
    cpu: "1"
    memory: 1Gi
    minReplicas: 1
    maxReplicas: 3
  environments: [dev, prod]
```

### 2.2 约束

- 页面不允许任意 JavaScript；只允许平台提供的组件与数据绑定（P1 可评估沙箱 iframe）。
- 数据源必须是已注册的只读连接，凭据由平台托管，页面不能直连数据库。
- 触发器必须有独立密钥/签名，Webhook 走统一入口与限流。
- 应用只能引用同租户、已发布的 Agent 版本；引用关系写入版本快照，禁止「运行时跟随最新」。

## 3. 部署单元与隔离

### 3.1 单元设计（P1 实现，P0 仅约定）

```text
OCI Bundle: registry/forge-apps/{tenant}/{app}:{version}
  ├── manifest.json          # 版本、依赖、摘要
  ├── agents/                # Agent 定义与提示词快照
  ├── pages/                 # 页面 JSON
  ├── assets/                # 静态资源
  └── migrations/            # 可选，应用私有数据（P2）
```

部署单元二选一：

| 方案 | 隔离 | 成本 | 适用 |
| --- | --- | --- | --- |
| 每应用独立 namespace + Deployment | 强 | 高（每个应用至少 1 Pod） | 大型/合规客户 |
| 共享应用运行时 + 逻辑隔离 | 中 | 低 | 中小租户、内部应用 |

P1 默认采用「共享运行时 + 每应用独立 ServiceAccount/NetworkPolicy/配额」，仅对 L1/L2 租户提供独立 namespace。

### 3.2 隔离要求

- 应用运行时只能调用平台 API（模型、知识、工具），不能直接访问数据库或其他租户服务。
- 每个应用独立配额：CPU/内存、请求数、模型 token、并发 Run。
- Ingress 按 `{app}-{tenant}.apps.forge.example.com` 或统一路径 `/apps/{tenant}/{app}` 路由；TLS 证书自动签发。
- 应用不能读取平台环境变量与挂载卷；密钥通过短期令牌注入。
- 构建产物签名 + 摘要校验；禁止从公网拉取任意依赖。

## 4. 发布与回滚

```mermaid
flowchart LR
    A["AppVersion 发布"] --> B["构建 Bundle<br/>校验/签名"]
    B --> C["部署 dev"]
    C --> D["自动冒烟<br/>健康检查/契约测试"]
    D --> E["部署 prod<br/>蓝绿/金丝雀"]
    E --> F["健康达标<br/>切流 100%"]
    F --> G["保留上一版本<br/>用于回滚"]
    E -- 失败 --> H["自动回滚"]
```

| 阶段 | 检查 |
| --- | --- |
| 构建 | Agent 引用存在、页面 schema 合法、资源规格在配额内、无高危依赖 |
| 部署 | Pod 就绪、健康检查通过、触发器注册成功 |
| 冒烟 | 一次端到端对话、一次页面加载、一次触发器调用 |
| 灰度 | 5% → 25% → 100%，观察错误率、延迟、成本 |
| 回滚 | 一键切回上一版本；配置与 Agent 版本一并回滚；数据迁移不回滚（P2 才支持有状态应用） |

**版本不可变**：`AppVersion` 发布后不可修改；回滚是切换指针，不重新构建。

## 5. SPI（P0 冻结）

```java
public interface AppManifestBuilder {
    AppBundle build(AppVersion version, BuildContext context);
    ValidationResult validate(AppVersion version);
}

public interface AppRuntimeProvisioner {
    ProvisionResult provision(AppDeploymentSpec spec);
    void promote(String deploymentId, Environment target);
    void rollback(String deploymentId, String targetRevision);
    void destroy(String deploymentId);
}

public interface AppTriggerHandler {
    boolean supports(AppTriggerType type);
    void register(AppTriggerSpec spec, TriggerCallback callback);
    void unregister(String triggerKey);
}

public interface AppPageSchemaValidator {
    ValidationResult validate(JsonNode pageSchema);
}
```

P0 提供：

- `NoopAppRuntimeProvisioner`：所有方法抛 `FeatureNotEnabledException`。
- `StrictAppManifestBuilder`：只做 schema 校验，不构建产物。
- Feature Flag：`app.platform.enabled=false`；开启后接口仍返回 501，直到 P1 实现完成。

## 6. API 契约（P0 仅定义）

| 方法 | 路径 | 说明 | P0 行为 |
| --- | --- | --- | --- |
| `GET` | `/api/v1/apps` | 应用列表 | 501 或空列表（按开关） |
| `POST` | `/api/v1/apps` | 创建应用 | 501 |
| `GET` | `/api/v1/apps/{appId}` | 应用详情 | 501 |
| `POST` | `/api/v1/apps/{appId}/versions` | 创建版本（draft） | 501 |
| `POST` | `/api/v1/apps/{appId}/versions/{v}:validate` | 校验 | 501 |
| `POST` | `/api/v1/apps/{appId}/versions/{v}:publish` | 发布版本 | 501 |
| `POST` | `/api/v1/apps/{appId}/deployments` | 部署到环境 | 501 |
| `POST` | `/api/v1/deployments/{id}:promote` | 推进/切流 | 501 |
| `POST` | `/api/v1/deployments/{id}:rollback` | 回滚 | 501 |
| `GET` | `/api/v1/deployments/{id}` | 部署状态 | 501 |

统一错误：

```json
{
  "type": "https://forge.example.com/errors/feature-not-enabled",
  "title": "Feature not enabled",
  "status": 501,
  "code": "FEATURE_NOT_ENABLED",
  "detail": "应用构建与部署将在 P1 提供",
  "traceId": "4bf92f3577b34da6"
}
```

## 7. 数据表（P0 冻结 DDL，不执行迁移）

```sql
CREATE TABLE cp.app (
    id            uuid PRIMARY KEY,
    tenant_id     uuid NOT NULL,
    key           text NOT NULL,
    name          text NOT NULL,
    description   text,
    owner_id      uuid NOT NULL,
    status        text NOT NULL DEFAULT 'active',
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, key)
);

CREATE TABLE cp.app_version (
    id              uuid PRIMARY KEY,
    app_id          uuid NOT NULL REFERENCES cp.app(id),
    tenant_id       uuid NOT NULL,
    version         int NOT NULL,
    spec            jsonb NOT NULL,
    bundle_digest   text,
    status          text NOT NULL DEFAULT 'draft',  -- draft/published/deprecated
    created_by      uuid NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (app_id, version)
);

CREATE TABLE cp.app_deployment (
    id              uuid PRIMARY KEY,
    app_id          uuid NOT NULL REFERENCES cp.app(id),
    app_version_id  uuid NOT NULL REFERENCES cp.app_version(id),
    tenant_id       uuid NOT NULL,
    environment     text NOT NULL,                   -- dev/staging/prod
    unit_ref        text,                            -- namespace/deployment 标识
    status          text NOT NULL,                   -- pending/deploying/active/failed/rolled_back
    health          jsonb NOT NULL DEFAULT '{}'::jsonb,
    previous_id     uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE cp.app_trigger (
    id              uuid PRIMARY KEY,
    app_id          uuid NOT NULL REFERENCES cp.app(id),
    tenant_id       uuid NOT NULL,
    type            text NOT NULL,                   -- webhook/schedule/channel/event
    key             text NOT NULL,
    config          jsonb NOT NULL,
    secret_ref      text,
    enabled         boolean NOT NULL DEFAULT true,
    UNIQUE (app_id, key)
);

ALTER TABLE cp.app ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.app_version ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.app_deployment ENABLE ROW LEVEL SECURITY;
ALTER TABLE cp.app_trigger ENABLE ROW LEVEL SECURITY;
-- 策略与 cp 其他表一致：tenant_id = current_setting('forge.tenant_id')::uuid
```

## 8. P1 实施顺序（不在 P0 承诺）

1. 页面渲染器（chat/dashboard/form 三类组件）+ 应用访问控制。
2. Bundle 构建与签名、共享应用运行时、触发器注册。
3. 蓝绿发布、健康检查、自动回滚、配额与计费。
4. 独立 namespace 模式（L1/L2 租户）、自定义域名与证书。
5. 应用级分析（使用量、满意度、成本）与模板市场。

## 9. 风险与前置条件

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| 任意页面/代码导致 XSS/数据外泄 | 高 | 禁用任意 JS、CSP、数据源白名单、应用级 ServiceAccount |
| 多租户应用托管资源争抢 | 高 | 独立配额、优先级、限流、隔离等级 |
| 构建供应链攻击 | 高 | 依赖锁定、产物签名、镜像扫描、禁止公网拉取 |
| 回滚不彻底 | 中 | 版本不可变 + 配置/Agent 一并回滚；有状态应用 P2 才支持 |
| 触发器被滥用 | 中 | 独立密钥、签名、限流、IP 白名单 |
| 与 P0 核心争抢研发资源 | 高 | P0 只冻结契约，实现排入 P1，不承诺日期 |

**前置条件**：P1 启动前需要确认应用托管模式（共享/独立 namespace）、是否允许自定义域名、应用是否需要私有数据存储、计费方式。

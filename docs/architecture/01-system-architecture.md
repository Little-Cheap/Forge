# 01 总体架构

## 1. 目标与非目标

**目标**

- 多租户企业平台，P0 支撑知识问答、客服、报表生成、通用助手四类场景。
- 统一接入 Web、飞书、企业微信（P0）与微信客服/公众号（P0 可选）。
- Agent 具备工具调用、长期记忆、多智能体协作、长任务断点续跑与安全沙箱。
- 模型调用可路由、可配额、可计量、可接私有模型。
- 企业系统通过 MCP 接入，具备注册、审批、凭据与审计治理。
- 为「应用构建 + 一键部署」和远期 OT 域预留清晰扩展位，但 P0 不实现。

**非目标（P0）**

- 不做每租户独立集群、跨区域多活、计费支付、模型训练。
- 不做应用页面 DSL 的实际渲染与托管，只冻结模型与接口。
- 不做 Service Mesh、Kafka、OPA、独立向量数据库。
- 不做 OT 协议（OPC-UA/Modbus）直连，只预留连接器与安全域边界。

## 2. 架构原则

1. **控制面与数据面分离**：配置变更低频、执行高频长连接；两者独立扩缩容、独立故障域。
2. **数据所有权单一**：每张表只有一个写入服务；跨域只走内部 API 或事件，禁止跨 schema 直读。
3. **租户上下文全程透传**：HTTP、Reactor、线程池、队列、沙箱、对象存储键都必须携带 `tenant_id`。
4. **默认拒绝**：权限、工具调用、出网、模型路由均默认拒绝，显式放行。
5. **可恢复优先于不失败**：长任务允许失败，但必须能恢复、能重放、能对账。
6. **复用优先，自研有边界**：协议与推理循环复用上游；平台治理与商业能力自研。
7. **P0 最小组件集**：每引入一个中间件都要说明不可替代性；能用 PostgreSQL/Redis 解决的不新增组件。

## 3. 分层视图

```mermaid
flowchart TB
    subgraph L1["L1 接入层"]
        Console["Forge Console<br/>React SPA"]
        IM["飞书 / 企业微信 / 微信"]
        OpenAPI["企业 OpenAPI / Webhook"]
    end

    subgraph L2["L2 边缘层"]
        Ingress["Ingress + WAF<br/>TLS / 限流 / 路由"]
    end

    subgraph L3["L3 控制面 forge-api"]
        IAM["租户与 IAM"]
        Registry["Agent / Team 注册中心"]
        MCPReg["MCP / 工具注册中心"]
        ChannelCfg["渠道配置与身份映射"]
        AppExt["应用构建扩展位"]
        AuditQ["审计查询"]
    end

    subgraph L4["L4 数据面"]
        Runtime["forge-runtime<br/>会话 / 编排 / 工具 / 事件流"]
        Worker["forge-runtime-worker<br/>任务队列 / 知识库摄取"]
        ModelGW["forge-model-gateway"]
        ChannelGW["forge-channel-gateway"]
        Sandbox["沙箱 Pod<br/>K8s + gVisor"]
    end

    subgraph L5["L5 基础设施"]
        PG[("PostgreSQL 16<br/>pgvector + RLS")]
        Redis[("Redis 7<br/>Streams / 配额 / 缓存")]
        OSS[("S3 / MinIO<br/>文件 / 事件归档")]
        OTel["OTel + Prometheus<br/>Loki + Tempo"]
        KMS["KMS / Secret Store"]
    end

    Console --> Ingress
    IM --> Ingress
    OpenAPI --> Ingress
    Ingress --> IAM
    Ingress --> Runtime
    Ingress --> ModelGW
    Ingress --> ChannelGW
    ChannelGW --> Runtime
    ChannelGW --> ChannelCfg
    Runtime --> ModelGW
    Runtime --> Sandbox
    Runtime --> Registry
    Runtime --> MCPReg
    Worker --> PG
    IAM --> PG
    Registry --> PG
    MCPReg --> PG
    ChannelCfg --> PG
    Runtime --> PG
    Runtime --> Redis
    Runtime --> OSS
    ModelGW --> Redis
    ModelGW --> PG
    ChannelGW --> Redis
    Runtime --> OTel
    ModelGW --> OTel
    ChannelGW --> OTel
    Runtime --> KMS
    ModelGW --> KMS
    MCPReg --> KMS
```

**分层职责**

| 层 | 职责 | 不允许做的事 |
| --- | --- | --- |
| L1 接入 | 人机界面、IM 消息、企业系统调用 | 不直接持有模型密钥、不直接访问数据库 |
| L2 边缘 | TLS 终止、WAF、按路径路由、全局限流 | 不做业务鉴权（只做粗粒度 IP/流量控制） |
| L3 控制面 | 租户、身份、配置、注册、审计查询 | 不执行 Agent、不持有运行时状态 |
| L4 数据面 | 会话、推理、工具、模型调用、消息收发 | 不修改控制面配置；不跨租户共享内存状态 |
| L5 基础设施 | 存储、观测、密钥 | 不承载业务逻辑 |

### 3.1 场景到能力映射

| 场景 | 主链路 | 关键能力 | P0 |
| --- | --- | --- | --- |
| 企业知识问答 | Web/IM → runtime → 混合检索 → 模型 → 引用 | 摄取、ACL 过滤、rerank、引用与拒答 | 是 |
| 智能客服 | 渠道 → 身份映射 → runtime → MCP 工单/CRM → 人工接管 | 渠道、工具审批、接管、会话延续 | 是 |
| 报表生成 | Web → runtime → 只读 SQL/沙箱 → 图表/文件产物 | 沙箱、产物、模板、下载鉴权 | 是 |
| 通用助手 | Web/IM → runtime → 工具 + 记忆 | 记忆、文件、内置工具 | 是 |
| 应用构建 | 控制台 → 应用模型 → 部署单元（P1） | 页面 DSL、触发器、发布回滚 | 否（仅契约） |
| OT 智能中枢 | 边缘连接器 → MCP → 审批 → 下发/回执 | 安全域隔离、双人复核、审计 | 否（P2） |

## 4. 部署视图

```mermaid
flowchart LR
    subgraph Internet["公网"]
        User["用户 / IM 平台"]
    end

    subgraph K8s["Kubernetes 集群（单区域）"]
        subgraph EdgeNS["namespace: forge-edge"]
            IG["Ingress / WAF"]
        end
        subgraph CoreNS["namespace: forge-core"]
            API["forge-api x N"]
            RT["forge-runtime-api x N"]
            WK["forge-runtime-worker x N"]
            MG["forge-model-gateway x N"]
            CH["forge-channel-gateway x N"]
            WEB["forge-console（静态资源）"]
        end
        subgraph SandboxNS["namespace: forge-sandbox"]
            SBX["沙箱 Pod（按 Run 创建）"]
        end
        subgraph DataNS["namespace: forge-data（或托管服务）"]
            PG[("PostgreSQL 主从")]
            RD[("Redis Cluster")]
            S3[("对象存储")]
        end
        subgraph ObsNS["namespace: forge-observability"]
            OTEL["OTel Collector"]
            PROM["Prometheus / Grafana / Loki / Tempo"]
        end
    end

    subgraph External["外部依赖"]
        IdP["企业 IdP（OIDC/SAML）"]
        LLM["公有云模型 API"]
        VLLM["私有 vLLM 集群"]
        MCP["企业系统 MCP Server"]
    end

    User --> IG
    IG --> API
    IG --> RT
    IG --> CH
    IG --> MG
    IG --> WEB
    API --> PG
    API --> IdP
    RT --> PG
    RT --> RD
    RT --> S3
    RT --> MG
    RT --> SBX
    MG --> LLM
    MG --> VLLM
    RT --> MCP
    CH --> RT
    CH --> RD
    WK --> PG
    WK --> S3
```

**部署规则**

- `forge-runtime-api` 与 `forge-runtime-worker` 使用同一镜像、不同 Spring profile；API 无状态，Worker 通过租约竞争任务。
- 沙箱在独立 namespace，`RuntimeClass=gvisor`，默认 `NetworkPolicy` 拒绝所有出网，仅允许访问工具代理与对象存储。
- 模型网关只暴露 ClusterIP，公网不可达；出网通过固定 egress IP/代理，便于供应商白名单。
- 控制面与数据面使用独立 ServiceAccount、独立 DB 角色、独立 HPA 指标。
- P0 单区域多可用区；PostgreSQL 流复制 + PITR；对象存储开启版本化。

## 5. 服务边界与数据所有权

| 服务 | 拥有的 schema | 核心职责 | 明确不做 |
| --- | --- | --- | --- |
| `forge-api` | `cp`、`audit` | 租户、用户、角色、Agent/Team 定义与版本、MCP 注册、渠道账号配置、应用扩展位、审计写入与查询 | 不执行 Run、不调用模型、不处理渠道消息体 |
| `forge-runtime` | `rt`、`kb` | 会话、Run/Turn、编排、工具执行、审批、记忆、知识库摄取与检索、事件流 | 不修改 Agent 定义、不管理用户角色、不持有模型密钥 |
| `forge-model-gateway` | `gw` | 模型路由、配额、计量、供应商凭据、私有模型健康检查 | 不感知业务会话内容（只透传必要元数据）、不存消息正文 |
| `forge-channel-gateway` | `ch` | Webhook 验签、消息规范化、身份/会话映射、出站发送与重试 | 不做推理、不直接访问 `rt`/`cp` 表 |

**跨域访问规则**

```mermaid
flowchart LR
    CH["channel-gateway<br/>ch.*"] -- 内部 API --> API["forge-api<br/>cp.*"]
    CH -- 内部 API --> RT["forge-runtime<br/>rt.*"]
    RT -- 内部 API（配置只读 + 缓存） --> API
    RT -- 内部 API（模型调用） --> MG["model-gateway<br/>gw.*"]
    MG -- 内部 API（路由配置只读） --> API
    API -- Outbox/事件 --> RT
    API -- 审计批量写入 --> AUD[("audit.*")]
    RT -- 审计批量写入 --> AUD
    MG -- 用量/审计 --> AUD
    CH -- 审计 --> AUD
```

内部 API 统一前缀 `/internal/v1`，仅接受服务令牌（短期 JWT，`aud` 为具体服务），并由 NetworkPolicy 限制来源。

## 6. 对外 API 路由

| 路径前缀 | 目标服务 | 认证方式 |
| --- | --- | --- |
| `/api/v1/auth/**`、`/api/v1/tenants/**`、`/api/v1/users/**`、`/api/v1/roles/**` | `forge-api` | 用户 JWT / SSO |
| `/api/v1/agents/**`、`/api/v1/teams/**`、`/api/v1/mcp-servers/**`、`/api/v1/tool-policies/**` | `forge-api` | 用户 JWT + RBAC/ABAC |
| `/api/v1/channel-accounts/**` | `forge-api` | 用户 JWT + RBAC |
| `/api/v1/channel-identities/**` | `forge-channel-gateway` | 用户 JWT + RBAC |
| `/api/v1/apps/**`、`/api/v1/deployments/**`（P0 仅契约） | `forge-api` | 用户 JWT + RBAC |
| `/api/v1/audit-logs/**`、`/api/v1/usage/**`、`/api/v1/quotas/**` | `forge-api` | 用户 JWT + 审计员角色 |
| `/api/v1/sessions/**`、`/api/v1/runs/**`、`/api/v1/approvals/**`、`/api/v1/artifacts/**` | `forge-runtime` | 用户 JWT + 会话归属校验 |
| `/api/v1/knowledge-bases/**`、`/api/v1/documents/**` | `forge-runtime` | 用户 JWT + KB 权限 |
| `/v1/chat/completions`、`/v1/embeddings`、`/v1/rerank`、`/v1/models` | `forge-model-gateway` | 内部令牌（仅 runtime/worker） |
| `/channels/{type}/{accountKey}/events` | `forge-channel-gateway` | 渠道签名校验（无用户 JWT） |
| `/internal/v1/**` | 各服务 | 服务令牌 + NetworkPolicy |

控制台会同时访问 `forge-api` 与 `forge-runtime`，因此前端需要按域名/路径配置两个 base URL，或统一由 Ingress 按路径转发。

## 7. agentscope-java 复用边界

| 能力 | 上游模块/抽象 | Forge 使用方式 | 自研补充 |
| --- | --- | --- | --- |
| ReAct 推理循环 | `agentscope-core`：`ReActAgent` | 单 Agent 场景直接使用；由统一 `AgentExecutionPort` 包装 | 生命周期、配额、租户上下文注入 |
| Harness 工程能力 | `agentscope-harness`：`HarnessAgent` | 提示词、工作区、技能、上下文压缩、子 Agent | Agent 定义编译、版本快照、发布校验 |
| 事件流 | 32 类类型化事件、`streamEvents()` | 映射为 Forge 事件信封，SSE/WebSocket 推前端 | 事件持久化、断点续传、跨副本分发 |
| 消息模型 | `ContentBlock`（文本/文件/图片/音视频/工具结果） | 入站消息规范化后转为 `UserMessage` | 渠道附件转存、大小与类型校验 |
| 工具调用 | `Toolkit`、MCP 客户端 `mcp-core` | 注册内置工具与 MCP 工具 | 策略、审批、凭据注入、结果脱敏、审计 |
| 权限系统 | 三态 allow/approval/deny | 作为执行期最后一道闸门 | 组织级策略、审批中心、四眼原则 |
| Middleware | `onAgent/onReasoning/onActing/onModelCall/onSystemPrompt/onAgentStateReady` | 注入租户校验、预算、审计、PII、提示词增强 | 中间件注册与顺序治理 |
| 会话与状态 | `AgentSession`、`AgentStateStore`（Redis/PostgreSQL/MySQL 等） | PostgreSQL 后端 + 租户前缀键 | Run 级检查点、跨副本路由、归档 |
| 工作区与文件 | 可插拔文件系统（本地/共享存储/沙箱） | 对象存储作为共享工作区，Pod 本地缓存 | 配额、清理、产物登记 |
| 沙箱 | Docker/Kubernetes/E2B/AgentRun 沙箱 | Kubernetes provider + gVisor | 资源配额、网络策略、镜像白名单、TTL |
| 多智能体 | `agent_spawn` / `agent_send`、远程子 Agent、事件转发 | Supervisor/Pipeline 团队编排 | 团队定义、成员预算、深度与并发限制 |
| 渠道连接器 | `agentscope-extensions-channel`（飞书/企微/微信/钉钉） | 作为协议适配器被 `forge-channel-gateway` 包装 | 多租户账号、身份映射、统一会话、去重限流 |
| RAG | `agentscope-extensions-rag` 检索抽象 | 复用检索接口，底层接 pgvector | 摄取流水线、ACL 过滤、混合检索、评测 |
| 分布式部署 | Redis/PostgreSQL 状态存储、`DistributedBackend` | 运行时无状态化 | 多租户键空间、配置热更新、灰度 |
| 协议 | A2A / AG-UI | P0 控制台可用 AG-UI 渲染；A2A 放 P1 | 网关鉴权、租户隔离 |
| 可观测 | OpenTelemetry 埋点 | 接入统一 OTel Collector | 租户维度指标、成本看板、告警 |
| 长任务 | `agentscope-durable`（2.1 开发中） | 不用于 P0；持续评估 | Run 状态机、租约、检查点、幂等（D5） |

**结论**：P0 的 Agent 执行能力大部分来自上游，Forge 自研集中在「多租户治理 + 商业计量 + 企业集成 + 应用平台」。

## 8. 扩展点（SPI）

P0 需要冻结以下接口，避免后续应用平台与 OT 接入时改动核心：

| SPI | 作用 | P0 实现 |
| --- | --- | --- |
| `ModelProviderPort` | 模型供应商适配（chat/embedding/rerank） | DashScope、OpenAI 兼容、vLLM |
| `RetrievalPort` | 向量/关键词/混合检索 | pgvector + tsvector |
| `ToolConnector` | 工具连接器（MCP/OpenAPI/HTTP/内置） | MCP、内置 HTTP |
| `CredentialStore` | 凭据读写与轮换 | PostgreSQL + KMS 信封加密 |
| `ChannelAdapter` | 渠道协议适配 | 飞书、企业微信、Web |
| `SandboxProvider` | 沙箱生命周期 | Kubernetes + gVisor |
| `AgentExecutionPort` | Run 执行引擎 | agentscope HarnessAgent |
| `AppRuntimeProvisioner` | 应用部署单元创建/升级/回滚 | P0 仅接口与空实现 |
| `AuditSink` | 审计事件投递 | Outbox + 内部批量接口 |
| `NotificationPort` | 审批/告警通知 | 站内信 + 飞书卡片（P0） |

## 9. 关键链路

### 9.1 Web/IM 消息到流式回复（含工具审批）

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户
    participant CH as channel-gateway
    participant RT as forge-runtime
    participant MG as model-gateway
    participant SBX as 沙箱/工具
    participant DB as PostgreSQL

    U->>CH: 飞书/微信/Web 消息
    CH->>CH: 验签 + 去重 + 身份映射
    CH->>RT: POST /internal/v1/runs（规范消息）
    RT->>DB: 创建/加载 Session，创建 Run
    RT-->>CH: 202 + runId（渠道立即 ACK）
    RT->>MG: 模型调用（流式，带租户/Agent/Run）
    MG-->>RT: token 流 + usage
    RT-->>CH: 事件流（text.delta）
    CH-->>U: 分段更新/卡片刷新
    RT->>SBX: 工具调用（策略=allow）
    SBX-->>RT: 结果（脱敏后回注上下文）
    RT->>DB: 持久化事件、检查点、usage
    RT-->>CH: run.completed
    CH-->>U: 最终消息 + 引用/产物链接
```

审批分支：工具策略为 `approval` 时，运行时不执行工具，发出 `tool.call.approval_required` 并进入 `waiting_approval`；审批人在控制台或飞书卡片上批准后，Run 从检查点恢复。

### 9.2 Agent 发布到运行时生效

```mermaid
sequenceDiagram
    autonumber
    participant Dev as 开发者
    participant API as forge-api
    participant DB as cp schema
    participant BUS as Redis Pub/Sub
    participant RT as forge-runtime

    Dev->>API: POST /agents/{id}/versions（draft）
    Dev->>API: POST /agents/{id}/versions/{v}:publish
    API->>API: 校验提示词/工具/模型策略/引用完整性
    API->>DB: 版本置为 published，更新 current_version
    API->>BUS: 发布配置失效事件（tenant, agentId, version）
    BUS-->>RT: 失效本地缓存
    RT->>API: GET /internal/v1/agent-versions/{id}（下次运行时）
```

运行时对 Agent 版本做 30s 本地缓存 + 显式失效；版本不可变，Run 固定引用 `agent_version_id`，保证可复现。

## 10. 非功能目标

| 维度 | P0 目标 | 验证方式 |
| --- | --- | --- |
| 可用性 | 99.9%（单区域） | 月度 SLI 统计；滚动发布不中断 SSE |
| 延迟 | 首 token p95 ≤ 2.5s；工具调用额外开销 p95 ≤ 150ms | k6 + 生产埋点 |
| 吞吐 | 2,000 活跃会话、200 Run/s 峰值入队 | 压测（见 10 文档） |
| 恢复 | Run 30s 内被接管；SSE 5s 内续传 | 混沌测试：杀 Pod、断网、Redis 主从切换 |
| 隔离 | 跨租户读 0 例 | 自动化越权测试矩阵 + 渗透测试 |
| 成本 | 计量偏差 ≤ 2% | 与供应商账单月度对账 |
| 安全 | 无高危漏洞；密钥不出网关；沙箱无特权 | SAST/DAST/镜像扫描/沙箱逃逸演练 |
| 可运维 | 一键部署、一键回滚；告警覆盖黄金指标 | Helm + Runbook 演练 |

## 11. 与远期 OT 域的边界（仅预留）

- OT 连接器作为独立 `ToolConnector` 实现，部署在边缘网关或隔离区，通过 MCP/消息队列与平台通信，**不直连产线网络**。
- 所有写操作（下发指令）必须 `approval`，且支持双人复核、时限、回执与超时熔断。
- 平台只存指令与回执审计，不承载实时控制闭环；实时性要求高的逻辑留在边缘。
- 数据模型预留 `connector_domain` 字段（IT/OT）与 `safety_level`，P0 不实现具体协议。

## 12. 架构守护规则

- 模块依赖用 ArchUnit 固化：`forge-runtime` 不得依赖 `forge-api` 的实现模块，只能依赖 `forge-contracts`。
- 禁止跨 schema SQL：CI 检查 SQL 中出现非本服务 schema 前缀即失败。
- 所有租户表必须有 `tenant_id`，CI 用元数据检查新表是否启用 RLS。
- 所有对外 API 必须有 OpenAPI 定义，契约变更需通过兼容性检查。
- 所有跨服务调用必须带 `X-Request-Id` 与 `traceparent`，否则拒绝。

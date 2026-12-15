# 架构决策记录（ADR）

> 本文记录 Forge P0 的 12 条关键决策。格式：背景 → 决策 → 理由 → 代价 → 变更触发条件。
> 新决策追加编号，不修改历史结论；被推翻的决策标记 `Superseded` 并指向新编号。

---

## D1 运行时内核复用 agentscope-java

**状态**：Accepted

**背景**：平台需要 ReAct 循环、事件流、工具调用、权限审批、沙箱、会话持久化、多智能体编排、MCP 客户端。自研周期长，且长尾问题（上下文压缩、工具参数修复、流式事件一致性）风险高。

**决策**：以 agentscope-java 2.0.x 作为 Agent 运行时内核，通过 Maven 依赖引入 `agentscope-core`、`agentscope-harness` 及所需扩展；不 fork，不修改上游源码。Forge 通过 `AgentDefinitionCompiler`、Middleware、Toolkit、`AgentStateStore`、Sandbox Provider 等公开扩展点接入。

**理由**：
- 2.0 GA 已具备事件流（32 类事件）、三态权限、Middleware、Workspace/Sandbox、子 Agent、Redis/MySQL/PostgreSQL 状态存储、A2A/AG-UI、渠道连接器。
- Apache-2.0 许可，商用与私有化交付无阻碍。
- 核心抽象（`HarnessAgent`、`RuntimeContext`、`ContentBlock`）与 Forge 需要的租户/用户/会话维度吻合。

**代价**：
- 受上游发布节奏约束；2.1 Durable 尚未 GA，长任务需自研过渡层（见 D5）。
- 上游 API 在 minor 版本仍可能调整，需要适配层与契约测试。
- 深度定制（如自定义事件类型）只能通过 Middleware/事件映射实现。

**变更触发条件**：上游出现无法绕过的安全漏洞且长期不修复；或 `agentscope-durable` GA 后接口与 Forge Run 模型严重冲突。

---

## D2 控制面与数据面分进程

**状态**：Accepted

**背景**：平台既要处理低频的管理配置请求，也要处理高并发、长连接的流式推理与不可信工具执行；两者安全等级、扩缩容曲线、故障影响面不同。

**决策**：P0 拆为 4 个 Java 服务（`forge-runtime` 以 api/worker 两种形态部署）：

| 进程 | 职责 | 对外暴露 |
| --- | --- | --- |
| `forge-api` | 租户/IAM、Agent/Team 注册、MCP 注册、渠道配置、应用（扩展位）、审计查询 | 控制台 API、内部 API |
| `forge-runtime` | 会话/Run、编排、工具执行、记忆、知识库检索、事件流、审批 | 会话/运行 API、SSE |
| `forge-model-gateway` | 多模型路由、配额、计量、BYOK | OpenAI 兼容 API（仅内网） |
| `forge-channel-gateway` | 渠道回调、验签、消息规范化、身份/会话映射 | 公网 Webhook |

`forge-runtime` 同一镜像提供 `api`（HTTP/SSE）与 `worker`（任务队列、知识库摄取）两种 profile，可独立扩缩容。

**理由**：
- 运行时执行不可信代码与外部工具，需要独立网络策略、资源配额与发布节奏。
- 模型调用是成本与限流中心，独立进程便于全局限流与故障隔离。
- 渠道 Webhook 是公网无认证入口，必须与后台管理 API 隔离。

**代价**：多 3 个部署单元、内部 API 与分布式追踪复杂度；跨进程一致性需要 Outbox/事件。

**变更触发条件**：P0 试点租户 < 3 且运维人力不足时，允许 `channel-gateway` 与 `forge-api` 合并部署（同镜像不同 profile），但网络入口仍分离。

---

## D3 单 PostgreSQL 集群 + 服务级 schema + RLS

**状态**：Accepted

**背景**：多租户隔离有四种常见做法：共享表 + `tenant_id`、共享库独立 schema、独立数据库、独立集群。P0 租户数量有限但数据敏感，需要强隔离证据，同时不想承担每租户一套中间件的运维成本。

**决策**：
- 一个 PostgreSQL 16 集群，按服务划分 schema：`cp`（控制面）、`rt`（运行时）、`kb`（知识库）、`ch`（渠道）、`gw`（模型网关）、`audit`（审计）。
- 每个 schema 由唯一服务写入，其他服务只能通过内部 API 访问，不跨 schema 直读。
- 所有含租户数据的表含 `tenant_id`，启用 Row Level Security；`cp.tenant` 以 `id` 为租户键，`cp.permission`/`cp.model_price` 等全局表除外。应用连接使用受限 DB 角色，平台运维使用独立 `BYPASSRLS` 角色且全程审计。
- 提供隔离等级：L0 共享（P0 默认）；L1 独立 schema/独立库（P1）；L2 独立集群（P2）。

**理由**：单集群降低 P0 运维成本；schema 边界为未来拆库预留路径；RLS 提供数据库层兜底，避免应用层漏加 `WHERE tenant_id`。

**代价**：
- RLS 依赖每个事务正确设置 `forge.tenant_id`，连接池、异步线程、批处理都可能丢失上下文，需要框架级强制与专项测试。
- 大租户可能造成邻居干扰，需要配额与慢查询治理。
- `BYPASSRLS` 运维通道是高风险面，需要双人审批与审计。

**变更触发条件**：单租户数据量 > 500GB 或合规要求物理隔离时，启用 L1；单集群写入瓶颈或跨区域时启用 L2。

---

## D4 向量检索先用 pgvector

**状态**：Accepted

**背景**：知识问答需要向量检索；引入 Milvus/Qdrant 会增加部署、备份、权限与多租户 namespace 管理成本。

**决策**：P0 使用 PostgreSQL + pgvector（HNSW），检索通过 `RetrievalPort` 抽象；默认混合检索（`tsvector` BM25 + 向量 + RRF 融合 + rerank）。超过容量阈值时新增 Qdrant/Milvus 实现，不改上层。

**理由**：少一个中间件；文档元数据、ACL 与向量同库，过滤与事务一致；P0 数据量预计 < 500 万 chunk，pgvector 可支撑。

**代价**：HNSW 构建与内存占用高；千万级 chunk 后召回与写入性能下降；跨租户大表需要分区与索引调优。

**变更触发条件**：单集群 chunk 数 > 1,000 万，或 P95 检索延迟 > 300ms，或需要多向量字段/稀疏向量。

---

## D5 长任务自研 Run 状态机，等待 Durable GA

**状态**：Accepted（过渡方案）

**背景**：客服与报表场景存在分钟级到小时级任务，需要断点续跑、人工审批等待、跨副本恢复。agentscope 2.1 的 Durable 模块仍在开发（持久 Turn、有序队列、暂停恢复、故障恢复）。

**决策**：P0 在 `forge-runtime` 自研 `Run/Turn/Step` 状态机：
- PostgreSQL 保存 Run 状态与检查点，Redis Streams 做任务队列，租约 + 心跳防重复执行。
- 每个 Step 结束写检查点；非幂等工具要求 `Idempotency-Key` 或人工审批。
- 通过 `AgentExecutionPort` 隔离执行引擎；Durable GA 后以其替换队列/检查点实现，Run 对外契约不变。

**理由**：不能把 P0 上线押在未 GA 的模块上；自研层只覆盖「任务生命周期」，推理循环仍由 agentscope 负责，代码量可控。

**代价**：需要自己处理租约失效、重复执行、事件重放、取消传播；与上游 Durable 未来能力存在重叠，迁移有一次性成本。

**变更触发条件**：`agentscope-durable` 发布 GA 且支持 PostgreSQL 后端、暂停恢复、事件重放；或自研层故障率超过 SLO。

---

## D6 模型网关自研，Provider Adapter 复用

**状态**：Accepted

**背景**：多模型路由、租户配额、成本计量、BYOK、私有模型接入是平台商业化与成本控制的核心，agentscope 只提供模型客户端抽象，不提供网关治理。

**决策**：自研 `forge-model-gateway`，对外提供 OpenAI 兼容 `/v1/chat/completions`、`/v1/embeddings`、`/v1/rerank`；内部复用 agentscope 的 provider 扩展（DashScope/OpenAI/Anthropic/Gemini/Ollama）作为上游适配器，或直接使用各厂商 SDK。网关独占模型凭据，运行时不接触明文密钥。

**理由**：配额与计量必须在唯一入口实现；BYOK 与私有模型需要统一凭据托管；故障转移与降级需要全局视角。

**代价**：多一跳网络与一个故障点；流式转发、token 计数、错误码映射需要精细实现；网关成为容量瓶颈，需要独立扩缩容。

**变更触发条件**：云厂商提供满足配额/计量/BYOK 要求的托管网关，且可私有化部署。

---

## D7 MCP 客户端复用，治理面自研

**状态**：Accepted

**背景**：MCP 是接入企业系统的标准协议；agentscope-core 已内置 `mcp-core` 客户端，支持工具发现与调用。

**决策**：协议层复用 agentscope MCP 客户端；自研注册中心、连接器生命周期、工具级策略、审批中心、凭据代理、出网控制与调用审计。

**理由**：协议实现跟紧规范即可，治理与安全才是企业差异点；避免重复实现 JSON-RPC、SSE/Streamable HTTP、stdio。

**代价**：MCP 规范演进（如授权模型）时需要跟随上游；stdio 型连接器在 K8s 中需要 sidecar 或改为远程传输。

**变更触发条件**：上游 MCP 客户端不支持所需传输或 OAuth 流程，且短期无计划。

---

## D8 渠道连接器复用，统一映射自研

**状态**：Accepted

**背景**：飞书、企业微信、微信的消息协议、验签、token 刷新差异大；agentscope 已提供 `agentscope-extensions-channel`（飞书、企微、微信、钉钉等）。

**决策**：渠道协议适配复用上游连接器；Forge 自研统一入站/出站消息模型、渠道账号管理、身份绑定、会话映射、去重、限流、人工接管与审计。

**理由**：减少协议适配工作量；统一模型让运行时与渠道解耦，新增渠道只实现适配器。

**代价**：上游连接器的抽象可能不完全满足多租户账号隔离，需要在适配层包装；渠道 API 变更需跟进。

**变更触发条件**：上游渠道模块停止维护，或需要支持其未覆盖的渠道（如小程序、抖音）。

---

## D9 Redis Streams + PostgreSQL Outbox，不引入 Kafka

**状态**：Accepted

**背景**：P0 需要任务队列、事件分发、异步审计与计量。Kafka 运维成本高，团队无现成集群。

**决策**：
- 任务队列与实时事件：Redis Streams（消费者组、ACK、pending 重投）。
- 可靠领域事件：业务表同事务写 `outbox`，后台 Relay 投递到 Redis Streams 或内部 API。
- 审计与用量：批量异步写入 PostgreSQL 分区表；P1 数据量增大后再引入 Kafka/ClickHouse。

**理由**：Redis 已在架构中（会话缓存、限流），复用组件；Outbox 保证「业务成功即事件不丢」；P0 吞吐（< 500 msg/s）足够。

**代价**：Redis 持久化与内存容量限制，不能作为唯一真相源；跨区域复制能力弱；Streams 运维工具不如 Kafka 成熟。

**变更触发条件**：事件吞吐 > 5,000 msg/s、需要跨区域复制、或审计分析查询拖慢 OLTP。

---

## D10 策略引擎内置，P1 可替换 OPA

**状态**：Accepted

**背景**：P0 权限模型是 RBAC + 少量属性条件（部门、密级、资源归属、环境）。引入 OPA 会增加策略分发、延迟与运维复杂度。

**决策**：在 `forge-api` 内实现策略评估器：
- RBAC 先判角色-权限，ABAC 再判属性条件，deny-overrides、默认拒绝。
- 策略以版本化 JSON 存储，评估结果与命中规则写入审计。
- 对外暴露 `PolicyDecisionPoint` 接口，P1 可替换为 OPA/Cedar。

**理由**：P0 策略数量 < 100 条，进程内评估 < 1ms；策略变更需要审计与灰度，内置更容易实现。

**代价**：策略表达能力有限（无复杂集合运算、无外部数据源）；多服务复用时需要 SDK 或集中评估。

**变更触发条件**：策略 > 500 条、需要业务方自助编写、或跨服务策略一致性要求提高。

---

## D11 SSO 以 OIDC 为主，SAML 经 Keycloak broker

**状态**：Accepted

**背景**：企业客户 IdP 多样（Azure AD、Okta、飞书、LDAP、自建）。直接实现 SAML 成本高。

**决策**：
- 平台原生支持 OIDC Authorization Code + PKCE，按租户配置 issuer/client/secret。
- SAML 2.0 与 LDAP 通过 Keycloak identity brokering 接入；Keycloak 作为可选组件。
- 用户按 `(tenant_id, idp_subject)` 唯一；支持 JIT provisioning 与域名发现；SCIM 2.0 放 P1。
- 保留 break-glass 本地管理员（强制 MFA、全程审计）。

**理由**：OIDC 覆盖大多数现代 IdP；Keycloak 承担协议差异，避免自研 SAMP 解析与签名校验。

**代价**：多一个可选组件；Keycloak 高可用与升级需要运维；SCIM 未覆盖前，离职用户依赖 IdP 登录阻断与定期对账。

**变更触发条件**：客户强制要求无额外组件的 SAML 直连，或 Keycloak 无法满足信创环境要求。

---

## D12 不 fork agentscope，只走扩展点

**状态**：Accepted

**背景**：平台可能需要修改上游行为（事件字段、工具调用细节、沙箱生命周期）。fork 会导致安全补丁与版本升级成本急剧上升。

**决策**：
- 生产依赖 Maven Central 固定版本，禁用 SNAPSHOT。
- 差异能力通过 Middleware、自定义 `Toolkit`、`AgentStateStore` 实现、Sandbox Provider、事件映射层实现。
- 必须的上游缺陷先提 PR；紧急情况用 `vendor-patch` 分支，最多保留一个 minor 周期，并记录在 ADR。

**理由**：保持升级路径；上游迭代快，fork 会迅速落后。

**代价**：部分需求实现更绕；受上游抽象限制；需要维护适配层与契约测试。

**变更触发条件**：上游项目停止维护，或安全漏洞超过 30 天未修复且影响生产。

---

## 决策与文档映射

| 决策 | 主要落点 |
| --- | --- |
| D1/D2/D12 | [01-system-architecture.md](./01-system-architecture.md)、[09-tech-stack-repo.md](./09-tech-stack-repo.md) |
| D3/D10/D11 | [02-tenancy-iam-audit.md](./02-tenancy-iam-audit.md) |
| D5 | [03-agent-runtime.md](./03-agent-runtime.md) |
| D6 | [04-model-gateway.md](./04-model-gateway.md) |
| D7 | [05-mcp-tool-registry.md](./05-mcp-tool-registry.md) |
| D8 | [06-channel-adapters.md](./06-channel-adapters.md) |
| D9 | [03-agent-runtime.md](./03-agent-runtime.md)、[08-data-model-api.md](./08-data-model-api.md) |
| D4 | [08-data-model-api.md](./08-data-model-api.md) |

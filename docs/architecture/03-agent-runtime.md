# 03 Agent 运行时

## 1. 定位

`forge-runtime` 是数据面核心，负责「把一次用户请求变成可恢复、可审计、可计量的智能体执行」。它不管理租户与权限配置，不持有模型密钥，不直接处理渠道协议。

运行时由两个部署形态组成，共享同一代码库与镜像：

| 形态 | 职责 | 扩缩容依据 |
| --- | --- | --- |
| `runtime-api` | 会话/消息 API、SSE 事件流、审批接口、产物下载、知识库查询 | 连接数、QPS、首 token 延迟 |
| `runtime-worker` | Run 调度与执行、工具调用、沙箱生命周期、知识库摄取、归档 | 队列深度、Run 并发、CPU/内存 |

```mermaid
flowchart TB
    subgraph Runtime["forge-runtime"]
        API["Runtime API<br/>JWT 校验 / SSE / 审批"]
        Session["SessionManager<br/>会话与状态"]
        Scheduler["RunScheduler<br/>租约 / 队列 / 恢复"]
        Exec["AgentExecutor<br/>agentscope HarnessAgent"]
        Orch["TeamOrchestrator<br/>Supervisor / Pipeline"]
        Tools["ToolExecutor<br/>策略 / 凭据 / 重试 / 脱敏"]
        Memory["MemoryService<br/>摘要 / 长期记忆"]
        RAG["KnowledgeService<br/>摄取 / 检索"]
        Events["EventPublisher<br/>持久化 + Redis + SSE"]
        SandboxMgr["SandboxManager<br/>K8s Pod 生命周期"]
        Approval["ApprovalService"]
    end

    API --> Session
    API --> Events
    Session --> Scheduler
    Scheduler --> Exec
    Exec --> Orch
    Exec --> Tools
    Exec --> Memory
    Exec --> RAG
    Exec --> SandboxMgr
    Exec --> Events
    Tools --> Approval
    Events --> PG[("rt schema")]
    Session --> PG
    Scheduler --> Redis[("Redis Streams")]
    Memory --> PG
    RAG --> PG
    SandboxMgr --> K8s["K8s API"]
```

## 2. Agent 定义与编译

### 2.1 定义格式

Agent 定义是**声明式 YAML**，由控制台编辑、校验、发布为不可变版本。运行时只读取已发布版本。

```yaml
apiVersion: forge/v1
kind: Agent
metadata:
  key: cs-assistant
  name: 客服助手
  description: 处理售前咨询与工单创建
spec:
  model:
    alias: forge-standard          # 指向模型网关的路由别名
    temperature: 0.2
    maxOutputTokens: 2048
    fallbackAlias: forge-economy
  prompt:
    systemRef: prompts/cs-assistant.md   # 版本化文件，随 Agent 版本快照
    variables:
      - name: company_name
        required: true
  tools:
    - ref: builtin:knowledge_search
    - ref: mcp:crm.create_ticket
      policy: approval
    - ref: mcp:crm.find_customer
      policy: allow
  knowledge:
    kbRefs: [kb-product, kb-faq]
    topK: 6
    citation: required
  memory:
    longTerm: true
    scope: user                    # user / session / agent
    writePolicy: extractive        # off / explicit / extractive
  sandbox:
    enabled: false
  limits:
    maxTurns: 12
    maxTokensPerRun: 60000
    maxToolCallsPerRun: 20
    timeoutSeconds: 300
  guardrails:
    piiMasking: true
    promptInjection: warn          # off / warn / block
```

### 2.2 编译流程

```text
AgentVersion(spec) ──► AgentDefinitionCompiler ──► HarnessAgent.Builder
                          │
                          ├─ 解析 prompt 引用（对象存储快照）
                          ├─ 解析工具引用（内置 / MCP），做权限预检
                          ├─ 绑定模型别名与限额
                          ├─ 注入 Middleware（租户、预算、审计、PII、循环检测）
                          └─ 配置 Workspace（对象存储 + 本地缓存）
```

规则：

- 编译发生在每次 Run 开始时，产物是不可变 `AgentDefinition` 对象；同一 `agent_version_id` 在任何副本上编译结果一致。
- 发布时做静态校验：引用的工具存在且已授权、KB 存在、模型别名可用、提示词变量齐全、YAML schema 合法。
- 运行时不接受「未发布草稿」；调试运行使用 `draft` 版本但标记 `debug=true`，不进入正式审计计量。
- 提示词以文件形式随版本快照存对象存储，数据库只存引用与摘要，便于 diff 与回滚。

## 3. 会话与执行模型

### 3.1 对象关系

```mermaid
erDiagram
    SESSION ||--o{ RUN : contains
    RUN ||--o{ TURN : contains
    TURN ||--o{ STEP : contains
    RUN ||--o{ RUN_EVENT : emits
    RUN ||--o{ APPROVAL : requires
    RUN ||--o{ TOOL_INVOCATION : invokes
    RUN ||--o{ ARTIFACT : produces
    SESSION ||--o{ MEMORY_ITEM : owns
```

| 对象 | 说明 | 生命周期 |
| --- | --- | --- |
| Session | 用户与 Agent/Team 的长期会话，保存消息历史、摘要、长期记忆引用 | 长期，可归档 |
| Run | 一次任务执行，绑定 `agent_version_id`，是恢复、计量、审计单位 | 分钟到小时 |
| Turn | 一次「推理 + 行动」循环 | 秒到分钟 |
| Step | Turn 内的原子步骤：模型调用、工具调用、沙箱执行、审批等待、子 Agent | 可检查点 |
| RunEvent | 对外事件流与回放 | 热存 30 天，归档 180 天 |
| Artifact | 文件类产物 | 按租户策略 |

### 3.2 会话状态

- **短期状态**：消息列表、工具结果、上下文压缩结果，由 agentscope `AgentSession` + `AgentStateStore` 管理，PostgreSQL 后端。
- **Forge 扩展状态**：Run 变量（计划、待办、预算消耗、审批结果）、团队拓扑与成员状态，存 `rt.run_checkpoint`。
- **隔离键**：状态存储的 key 必须包含 `tenant_id/agent_id/session_id`，禁止只用 `session_id`。
- **跨副本恢复**：会话状态带版本号，写入使用乐观并发；版本冲突时重新加载并重放最后一个 Turn。
- **归档**：Session 超过 30 天无活动转冷存储；恢复时按需加载最近 N 条消息 + 摘要。

### 3.3 Run 状态机

```mermaid
stateDiagram-v2
    [*] --> queued
    queued --> running: 获得租约
    running --> waiting_approval: 工具需审批
    waiting_approval --> running: 批准
    waiting_approval --> canceled: 拒绝/超时
    running --> waiting_input: 需要用户补充
    waiting_input --> running: 收到输入
    running --> succeeded: 正常结束
    running --> failed: 不可重试错误/超过重试
    running --> canceled: 用户取消/预算耗尽
    running --> queued: 租约失效且可重试
    queued --> expired: 排队超时
    succeeded --> [*]
    failed --> [*]
    canceled --> [*]
    expired --> [*]
```

约束：

- 状态迁移只允许通过 `RunStateMachine`，每次迁移写 `run_event` 并更新 `run.state_version`。
- `waiting_*` 状态不占用 worker 并发槽位，等待期间资源释放。
- `canceled` 是终态，但允许用户基于同一 Session 创建新 Run 继续。

## 4. 执行链路

```mermaid
sequenceDiagram
    autonumber
    participant Client as 渠道/控制台
    participant API as runtime-api
    participant Q as Redis Streams
    participant W as runtime-worker
    participant AG as HarnessAgent
    participant TG as ToolExecutor
    participant MG as model-gateway
    participant DB as rt schema

    Client->>API: POST /api/v1/sessions/{id}/messages
    API->>DB: 校验会话归属，写入 user message
    API->>Q: 入队 Run（含 tenant/run/agentVersion）
    API-->>Client: 202 + runId + SSE 流
    W->>Q: 消费（消费者组，ACK）
    W->>DB: 获取租约（owner, expires_at）
    W->>AG: build(AgentDefinition) + streamEvents()
    AG->>MG: 模型调用（流式）
    MG-->>AG: token / tool_call
    AG-->>W: 事件
    W->>DB: 持久化事件（seq 递增）
    W-->>API: Redis Pub/Sub 转发
    API-->>Client: SSE 推送
    AG->>TG: 工具调用
    TG->>TG: 策略 → 审批 → 凭据 → 执行 → 脱敏
    TG-->>AG: 工具结果
    W->>DB: 写检查点、usage、run 状态
    W-->>API: run.completed 事件
    API-->>Client: SSE run.completed
```

关键点：

- **入队即返回**：渠道回调必须快速 ACK，推理异步执行。
- **事件先行持久化**：先写 `run_event` 再推送，保证断线可回放；推送失败不影响执行。
- **消费幂等**：`run_id + attempt` 唯一约束，重复消费直接跳过已完成步骤。

## 5. 多智能体编排

### 5.1 拓扑

| 拓扑 | 说明 | P0 |
| --- | --- | --- |
| `solo` | 单 Agent | 是 |
| `supervisor` | 协调者拆解任务，委派成员，汇总结果 | 是 |
| `pipeline` | 固定阶段串行，阶段间有类型化输入输出 | 是 |
| `parallel` | 扇出/汇聚，成员并行执行 | P1 |
| `handoff` | 按意图路由到专职 Agent，可来回转交 | P1 |
| `auto` | 根据目标自动生成团队与成员 | P1（需人工确认） |

### 5.2 团队定义

```yaml
apiVersion: forge/v1
kind: Team
metadata:
  key: report-team
  name: 报表生成团队
spec:
  topology: supervisor
  coordinator:
    agentRef: report-coordinator
  members:
    - agentRef: sql-analyst
      role: 数据查询与校验
      delegation: sync
      maxConcurrency: 1
    - agentRef: chart-builder
      role: 图表与文档生成
      delegation: background
      maxConcurrency: 2
  limits:
    maxDepth: 2
    maxMembers: 6
    maxTokensPerRun: 200000
    maxWallClockSeconds: 900
  synthesis:
    strategy: coordinator-summary
    requireCitations: true
```

运行时映射：

- 协调者用 agentscope 的 `agent_spawn` / `agent_send` 创建/唤醒成员；P0 使用同进程子 Agent，P1 支持远程子 Agent（跨副本路由）。
- 成员事件转发到父 Run 的事件流，前端按 `parentStepId` 折叠展示。
- 每个成员有独立预算上限，父 Run 预扣总量；成员超限只终止该成员，不拖垮团队。
- 成员工具权限 = 团队授权 ∩ 成员 Agent 定义；不允许成员通过委派获得更高权限。
- 深度限制 3，成员数限制 8（全局上限，团队配置不得超过），防止递归爆炸；同一成员并发受 `maxConcurrency` 限制。

### 5.3 委派契约

```json
{
  "taskId": "sub_01J8Z...",
  "parentRunId": "run_01J8Z...",
  "agentRef": "sql-analyst",
  "goal": "统计 2026 年 Q4 各区域销售额",
  "inputs": { "dateRange": ["2026-10-01", "2026-12-31"] },
  "constraints": { "maxTokens": 30000, "timeoutSeconds": 300 },
  "expectedOutput": { "format": "table", "schemaRef": "sales_by_region" }
}
```

- 委派结果必须结构化（JSON Schema 校验），避免协调者解析自然语言。
- 委派失败返回结构化错误（`retryable`、`reason`），协调者决定重试、换人或降级。
- 所有委派与结果写审计，记录父子 Run 关系，支持追溯。

## 6. 记忆体系

| 层 | 内容 | 存储 | 读取 | 写入 |
| --- | --- | --- | --- | --- |
| L0 工作记忆 | 当前 Session 消息与工具结果 | `rt` + agentscope 状态 | 每轮直接进入上下文 | 每轮追加 |
| L1 会话摘要 | 滚动摘要、关键决策、未完成事项 | `rt.session_summary` | 上下文压缩时注入 | 每 N 轮或超阈值 |
| L2 长期记忆 | 用户偏好、事实、历史结论 | `rt.memory_item` + `MEMORY.md` | 检索 top-k 注入 | 运行结束抽取 / 用户显式「记住」 |
| L3 企业知识 | 文档、FAQ、制度 | `kb` schema | RAG 检索 | 摄取流水线 |

规则：

- **命名空间**：`t/{tenantId}/a/{agentId}/u/{userId}`；Agent 级记忆与用户级记忆分开，跨 Agent 共享需显式配置。
- **写入策略**：默认 `extractive`——运行结束后用小模型抽取候选事实，经 PII 过滤与去重后写入；用户可关闭或要求确认。
- **读取**：按相似度 + 重要度 + 时效衰减排序，最多注入 8 条、总长 ≤ 800 token；注入为「提示块」而非系统提示，避免污染角色设定。
- **删除**：支持按用户/会话删除；租户删除触发异步清理；记忆删除不影响已归档审计。
- **配额**：每用户记忆条数与向量存储上限，按套餐配置。

## 7. 工具调用

### 7.1 调用管线

```mermaid
flowchart LR
    A["模型发起 tool_call"] --> B["参数 Schema 校验"]
    B --> C{"策略: allow / approval / deny"}
    C -- deny --> D["返回拒绝结果给模型 + 审计"]
    C -- approval --> E["创建审批请求, Run 挂起"]
    E --> F["审批通过"]
    C -- allow --> G["凭据代理注入"]
    F --> G
    G --> H["执行: 内置 / MCP / HTTP"]
    H --> I["结果大小限制 + 脱敏"]
    I --> J["回注上下文 + 审计 + 计量"]
    H -- 失败 --> K["分类重试 / 降级 / 返回错误"]
```

### 7.2 关键约束

| 项 | P0 策略 |
| --- | --- |
| 超时 | 内置 10s；MCP 30s；沙箱 300s；可配置但有上限 |
| 重试 | 仅幂等工具自动重试 2 次（指数退避 + 抖动）；写操作不自动重试 |
| 结果大小 | 单次 ≤ 256KB；超限截断并落对象存储，返回摘要 + 引用 |
| 并发 | 单 Run 工具并发 ≤ 4；同一工具全租户 QPS 限流 |
| 脱敏 | 手机号、身份证、银行卡、密钥模式匹配后掩码；可配置正则 |
| 审计 | 记录工具名、参数摘要（脱敏）、耗时、结果状态、错误码，不记录完整结果 |
| 凭据 | 只在执行瞬间解密注入，不进入上下文、不写日志、不返回模型 |

### 7.3 循环与异常防护

- 重复调用检测：同一工具 + 相同参数在 3 轮内重复 → 注入提示并限制。
- 最大轮次/最大工具调用/最大 token 三重熔断，触发即返回部分结果并标记 `LIMIT_EXCEEDED`。
- 模型输出工具参数非法：返回结构化错误让模型修正，连续 2 次失败终止该 Turn。

## 8. 长任务与断点续跑

### 8.1 任务调度

- **队列**：Redis Streams `rt:runs`，消费组 `runtime-workers`；每条消息含 `runId`、`tenantId`、`priority`、`enqueuedAt`。
- **租约**：worker 通过 `UPDATE rt.run SET lease_owner=?, lease_until=now()+30s WHERE id=? AND (lease_until IS NULL OR lease_until < now())` 原子获取。
- **心跳**：执行期间每 10s 续租；心跳失败立即停止执行，避免双写。
- **恢复**：独立 `RunReaper` 每 10s 扫描过期租约，按 `attempt < maxAttempts` 重新入队；超过则置 `FAILED` 并告警。
- **公平性**：按租户加权轮询，单租户最多占用 30% worker 并发，避免大租户饿死小租户。

### 8.2 检查点

| 时机 | 内容 | 存储 |
| --- | --- | --- |
| Turn 结束 | agentscope 会话状态、消息游标、预算消耗 | `rt.run_checkpoint`（JSONB，≤256KB） |
| 工具调用后 | 工具结果引用、步骤状态、幂等键 | `rt.run_checkpoint` + 对象存储 |
| 审批挂起前 | 待执行工具、参数摘要、审批 ID | `rt.approval` + checkpoint |
| 子 Agent 完成 | 子 Run 结果引用、团队进度 | 父 Run checkpoint |

大于 256KB 的状态写对象存储，数据库存 `state_ref` 与校验和。

### 8.3 幂等

- 每个 Step 有 `step_key = runId:turn:stepType:index`。
- 工具调用写 `rt.tool_invocation`，唯一键 `(run_id, step_key)`；重放时若已成功则直接复用结果，不再调用。
- 非幂等工具（发送消息、创建工单、付款）必须满足其一：业务幂等键、人工审批、或标记 `at-most-once` 并在恢复时要求用户确认。
- 沙箱执行使用工作区快照，重放时恢复到最近检查点。

### 8.4 执行中补充输入（Steering）

- 用户在 Run 运行中发送消息，写入 `rt.run_input`，不打断当前 Turn。
- worker 在 Turn 边界消费输入：合并为用户消息，更新计划；高优先级「停止」可中断当前模型流。
- P0 仅在 Turn 边界生效；agentscope-durable GA 后改用其原生 steer/inject。

### 8.5 取消

- 用户取消 → 设置 `cancel_requested=true`，worker 在下一个事件点检查。
- 正在进行的模型流：取消订阅；正在执行的工具：尽力中断，无法中断则等待完成但丢弃结果。
- 沙箱：立即删除 Pod；产物保留并标记「未完成」。
- 取消后写审计与计量（已消耗 token 仍计费）。

## 9. 沙箱隔离与资源配额

### 9.1 沙箱用途

- 代码解释器（报表生成、数据分析）
- 文件处理（PDF/Excel 解析、格式转换）
- 需要执行不可信脚本的工具

不启用沙箱的 Agent 只在运行时进程内执行受控工具（HTTP/MCP），不执行任意代码。

### 9.2 Pod 规格

```yaml
apiVersion: v1
kind: Pod
metadata:
  namespace: forge-sandbox
  labels:
    forge.tenant: t_01J8Z1AA
    forge.run: run_01J8Z9QQ
spec:
  runtimeClassName: gvisor
  automountServiceAccountToken: false
  securityContext:
    runAsNonRoot: true
    runAsUser: 10001
    seccompProfile: { type: RuntimeDefault }
  containers:
    - name: runner
      image: registry/forge-sandbox-python:3.12-2026.12
      resources:
        requests: { cpu: "500m", memory: "512Mi", ephemeral-storage: "1Gi" }
        limits:   { cpu: "2",    memory: "2Gi",   ephemeral-storage: "4Gi" }
      securityContext:
        allowPrivilegeEscalation: false
        readOnlyRootFilesystem: true
        capabilities: { drop: ["ALL"] }
      volumeMounts:
        - { name: workspace, mountPath: /workspace }
  volumes:
    - name: workspace
      emptyDir: { sizeLimit: "4Gi" }
  activeDeadlineSeconds: 1800
```

### 9.3 网络与配额

- `NetworkPolicy`：默认 deny-all egress；仅允许 DNS、对象存储（经 egress gateway）、工具代理；禁止访问集群内其他 namespace。
- 镜像白名单：仅允许平台维护的基础镜像，禁止 `latest` 标签；镜像签名校验（P1）。
- 配额维度：

| 维度 | 默认值（可租户配置） | 执行点 |
| --- | --- | --- |
| 单租户并发沙箱 | 10 | SandboxManager 令牌桶 |
| 单 Run 沙箱时长 | 30 分钟 | `activeDeadlineSeconds` |
| 空闲回收 | 5 分钟 | 控制器 |
| 单 Pod CPU/内存 | 2C/2Gi | K8s limits |
| 单租户沙箱 CPU 分钟/日 | 2,000 | 计量 + 配额 |
| 工作区大小 | 4Gi | emptyDir sizeLimit |

- 产物：沙箱内生成文件通过预签名 URL 上传对象存储，运行时不挂载宿主机目录。
- 清理：Run 结束、取消、超时都触发 Pod 删除；每日对账清理孤儿 Pod。

## 10. 上下文管理

- 上下文预算按模型窗口动态计算：系统提示 ≤ 15%，工具定义 ≤ 20%，记忆 ≤ 10%，检索 ≤ 25%，对话与工具结果占剩余。
- 超过 80% 触发压缩：保留目标、已完成步骤、关键发现、待办、引用；丢弃冗余工具输出（只留摘要 + 引用）。
- 大工具结果落盘，上下文只放前 N 行 + 文件引用，模型可按需读取。
- 压缩由 agentscope Harness 能力承担，Forge 通过 Middleware 注入租户级策略（是否保留原文、是否脱敏）。

## 11. 事件协议映射

> 下表为语义映射示意，实际事件名以上游版本为准；Forge 对外只暴露 `event` 信封中的 `type`，不泄露上游类名。

| agentscope 事件（示例） | Forge 事件 | 前端处理 |
| --- | --- | --- |
| `RUN_STARTED` / agent start | `run.started` | 展示运行状态 |
| `TEXT_BLOCK_DELTA` | `text.delta` | 追加文本 |
| text block end | `text.done` | 结束气泡 |
| `TOOL_CALL_START` | `tool.call.started` | 展示工具卡片 |
| tool result | `tool.call.completed` | 更新卡片、折叠结果 |
| approval required | `tool.call.approval_required` | 弹出审批 |
| subagent spawn/send | `subagent.started` / `subagent.completed` | 折叠子任务 |
| `AGENT_RESULT` | `run.completed` | 展示最终答案与引用 |
| error | `run.failed` | 错误提示 + 重试 |
| heartbeat | `heartbeat` | 保活，不渲染 |

事件信封：

```json
{
  "eventId": "evt_01J8Z...",
  "seq": 1024,
  "runId": "run_01J8Z...",
  "sessionId": "ses_01J8Z...",
  "tenantId": "t_01J8Z...",
  "type": "text.delta",
  "ts": "2026-12-15T10:00:00.123Z",
  "data": { "delta": "根据制度..." },
  "traceId": "4bf92f3577b34da6"
}
```

- `seq` 在 Run 内严格递增，SSE `id` 即 `seq`；客户端用 `Last-Event-ID` 断点续传。
- 事件持久化在 `rt.run_event`，热数据 30 天；超出后从对象存储回放（P1）。
- 事件内容分级：`text.delta` 含正文，仅会话参与者可读；审计只存摘要。

## 12. 失败、降级与容量

| 故障 | 行为 |
| --- | --- |
| 模型供应商 5xx/超时 | 网关切换备用路由；连续失败熔断 30s |
| 模型上下文超限 | 触发压缩后重试一次；仍失败则换长上下文模型 |
| 工具超时 | 返回结构化超时错误，模型可换工具或告知用户 |
| MCP Server 不可用 | 标记 unhealthy，跳过该工具并提示；10 分钟后重试 |
| Redis 不可用 | 拒绝新 Run（503），已运行 Run 继续；恢复后重建队列 |
| PostgreSQL 主库故障 | 只读降级：可查看历史，不可发新消息；主从切换后恢复 |
| worker 崩溃 | 租约过期后其他副本接管，从检查点续跑 |
| 事件推送失败 | 客户端重连回放；超过保留期提示重新生成 |

容量规划（P0）：

- 单 `runtime-api` 实例维持 5,000 条 SSE 连接（Reactor，非阻塞）。
- 单 `runtime-worker` 实例并发 100 个活跃 Run；阻塞型工具使用独立有界线程池（≤ 64），避免拖垮事件循环。
- 队列积压 > 1,000 或等待 p95 > 30s 触发 HPA 扩容 worker。
- 大租户可按 `tenant_id` 做 worker 亲和，P1 支持专属 worker 池。

## 13. P0 边界

**实现**：solo/supervisor/pipeline、会话持久化、事件回放、工具审批、检查点与恢复、K8s 沙箱、记忆读写、知识检索。

**不实现**：parallel/handoff/auto 团队、远程子 Agent 跨集群、agentscope-durable 原生队列、分布式事务、GPU 直通沙箱。

**待确认**：单 Run 最长时长（影响租约与成本）、是否允许用户自带代码镜像、是否需要 VPC 内网工具直连。

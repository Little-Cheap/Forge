# Forge 平台

多租户 Agent 平台。P0（M0 基础设施）+ P1（知识问答闭环 + 工单闭环）已落地：四个服务可编译启动，
本地依赖一条命令拉起，P0 表模型与 RLS、写操作审计、健康检查与配置管理可用；
P1 支持 txt/md 知识库摄取与 pgvector 检索、Mock/OpenAI 兼容模型网关、带引用的 SSE 流式问答、
会话消息持久化与答案反馈，以及问答转人工、工单工作台、指派、状态流转、评论与 SLA。

本轮**包含** `forge-console` React 控制台：问答页已接真实流式接口（引用、置信度、反馈、转人工），
知识库页已接真实上传、列表、状态、重建索引与删除，工单工作台与详情页已接真实筛选、游标分页、
指派、状态流转、公开评论/内部备注与 SLA；身份、租户、功能开关、审计与渠道健康继续走真实接口。
P2 报表与看板已落地：质量看板接真实 SQL 聚合与 ECharts，报表中心支持内置模板、参数化查询、
分页、CSV 导出与日/周定时推送（复用飞书出站、含重试与执行状态）。
P3 应用生成与一键部署已落地：应用/版本/部署/路由/访问策略六张表与 RLS、模板化创建向导、
草稿与发布、部署驱动 SPI（本地真实进程 + K8s 清单）、健康检查、失败回退、回滚与访问控制。
P4 多智能体团队协作已落地：Agent 定义与版本注册、模板批量生成、Supervisor / Pipeline 两种
最小协作拓扑、Run / Turn / Step 状态机、检查点与断点续跑、租户并发与每日配额、Mock 显式标注，
以及 Agent 工作室 / 团队编排 / 运行追踪三个控制台页面。
P5 MCP 工具注册与调用治理已落地：租户级 HTTP/SSE MCP 服务注册、凭据 AES-GCM 加密与掩码展示、
tools/list 缓存与 schema 校验、allow/approval/deny 三态策略、四眼审批与短期凭据租约、
Agent 运行时真实工具调用（超时/重试/出网白名单/统一错误/脱敏审计）及三个控制台治理页面。
仍**不包含**：任意自定义脚本沙箱、团队可视化拖拽画布、跨实例分布式运行队列、K8s 集群下发与
触发器接收端；相关能力以明确空状态、`rendered` 状态或限制说明占位，不伪造数据。

## P5 MCP 工具注册与调用治理（本次实现）

| 能力 | 实现 |
| --- | --- |
| 服务注册 | `cp.mcp_server` 支持 `streamable_http` 与 `sse`；租户级 key 唯一；`POST /api/v1/mcp-servers` 注册，`PATCH` 修改，`:enable/:disable` 启停，`:test` 真实 initialize + tools/list 健康检查 |
| 凭据托管 | 凭据写入 `cp.credential.ciphertext`（AES-256-GCM，主密钥来自 `FORGE_MCP_MASTER_KEY`）；接口只返回 `secretMasked`；OAuth2 client_credentials 在签发租约时换取短期 access token；`cp.credential_lease` 绑定 Run/工具、默认 60 秒过期 |
| 工具目录 | `:discover` 拉取 `tools/list`，校验工具名与 inputSchema，落 `cp.mcp_tool` 快照；全名 `mcp.{serverKey}.{toolName}`；缓存支持手动刷新，缺失工具标记停用；schema 宽松项写入 `schema_warnings` |
| 策略解析 | `cp.tool_policy` 支持 tenant/team/agent/user/role 主体；解析优先级：平台 critical deny > 租户 deny > Agent/团队 deny > Agent/团队 allow/approval > 租户策略 > 风险默认；高风险默认双人审批 |
| 四眼审批 | `rt.approval` + `rt.approval_decision`；发起人不能自批，同一审批人去重，`requiredApprovals` 默认高风险 2、其余 1；审批通过 Run 从 `waiting_approval` 恢复，拒绝/超时把拒绝结论返回模型 |
| 运行时调用 | `forge-runtime` 通过内部接口读绑定，申请短期凭据租约后真实调用 MCP `tools/call`；参数按 inputSchema 校验；超时 1-120 秒；仅幂等/只读工具自动重试（最多 2 次）；统一错误码；结果截断并标记为不可信数据 |
| 出网白名单 | endpoint host 必须命中连接器 `allowedHosts`；生产强制 HTTPS，拒绝云元数据、链路本地、回环与私网；本地仅允许显式声明的 `127.0.0.1/localhost` |
| 审计 | 每次工具调用写 `rt.tool_invocation`（参数摘要、脱敏预览、结果大小、重试、耗时、审批号），并通过 `AuditClient` 写 `tool.call.started/completed/denied/failed`、`approval.decision`；控制台只展示掩码 |
| 控制台 | `/mcp/servers` 服务注册/体检/发现/发布/停用、工具风险与默认策略、策略配置；`/mcp/approvals` 审批队列与四眼进度；`/mcp/invocations` 调用日志、脱敏参数与结果预览 |
| 本地验证 | `tools/mock-mcp-server/server.py` 是真实 HTTP MCP Server（强制 Bearer `mock-token`，支持 Streamable HTTP 与 SSE、幂等重试）；`make verify` 用它验证注册、发现、真实调用、四眼审批、deny、重试、脱敏与跨租户 |

P5 关键接口：

```text
GET    /api/v1/mcp-servers
POST   /api/v1/mcp-servers
GET    /api/v1/mcp-servers/{id}
PATCH  /api/v1/mcp-servers/{id}
POST   /api/v1/mcp-servers/{id}:discover
POST   /api/v1/mcp-servers/{id}:refresh
POST   /api/v1/mcp-servers/{id}:test
POST   /api/v1/mcp-servers/{id}:publish
POST   /api/v1/mcp-servers/{id}:enable
POST   /api/v1/mcp-servers/{id}:disable
GET    /api/v1/mcp-tools?serverId=
PATCH  /api/v1/mcp-tools/{id}
GET    /api/v1/tool-policies
POST   /api/v1/tool-policies
DELETE /api/v1/tool-policies/{id}
GET    /api/v1/approvals?status=&page=&pageSize=
GET    /api/v1/approvals/{id}
POST   /api/v1/approvals/{id}/decision
GET    /api/v1/tool-invocations?status=&toolRef=&page=&pageSize=
GET    /api/v1/tool-invocations/{id}
GET    /internal/v1/tool-bindings?agentId=&teamId=
POST   /internal/v1/credentials/{id}:lease
```

运行方式：`POST /api/v1/runs` 支持 `toolCalls: [{toolRef, arguments}]`（单次最多 10 个）。
Agent 定义中的工具引用使用 `mcp:{serverKey}.{toolName}`，运行时/策略/日志统一使用
`mcp.{serverKey}.{toolName}`。

迁移：`forge-api` 新增 `cp/V5__p5_mcp_governance.sql`（鉴权配置、schema 告警、团队策略、
凭据租约与 RLS），`forge-runtime` 新增 `rt/V8__p5_mcp_tool_invocation.sql`
（审批上下文、调用明细、`tool` step 类型与 RLS）。

与详设的已知偏差：

- 工具调用入口目前由 Run 的 `toolCalls` 显式驱动（模型侧工具选择尚未接入 OpenAI `tool_calls` 循环）；
- 审批等待使用运行线程每 1 秒轮询数据库，超时即拒绝；多副本部署需改为事件通知或租约队列；
- 出网校验在应用层做 DNS 解析与地址判断，未接入企业级 egress gateway / NetworkPolicy；
- 凭据主密钥目前是进程内 AES 数据密钥，生产建议改接 KMS/Vault 并做轮换；
- SSE 旧版传输按单次会话读取事件流，长连接断线重连与 session 续期未做。

本地验证：

```bash
make up                 # 依赖 + 编译 + 迁移 + 四个服务
make mock-mcp           # 可选：手动启动 mock MCP（verify 会自动拉起）
make verify             # 含 P5 注册/发现/真实调用/四眼审批/deny/重试/脱敏/跨租户断言
make console            # http://localhost:5173，进入 MCP 服务 / 审批队列 / 调用日志
```

## P4 多智能体团队协作（本次实现）

| 能力 | 实现 |
| --- | --- |
| Agent 注册 | `cp.agent` + `cp.agent_version`：`POST /api/v1/agents` 创建即生成不可变 v1 并发布；`GET /agents/{id}` 返回版本历史；`PATCH` 只改名称/描述/可见范围/归档状态，配置变更必须新版本 |
| 定义内容 | `forge/v1` JSON spec：模型别名、温度、最大输出；系统提示；工具引用与策略（`builtin:` / `mcp:`）；知识库 key；可见范围与角色；`maxTurns/maxSteps/timeoutSeconds/maxTokensPerRun`；护栏声明 |
| 模板 | 内置 `general_assistant`、`task_coordinator`、`research_analyst`、`report_writer`、`quality_reviewer`；手动创建可选模板再覆盖字段 |
| 批量生成 | `POST /api/v1/agents/batch` 只按固定模板复制 1-10 个，key 为 `前缀-序号`；不做无约束自主生成 |
| 团队拓扑 | `cp.team` + `cp.team_member`：Supervisor（协调者拆解 → 成员执行 → 汇总）与 Pipeline（成员顺序即阶段顺序）；成员必须同租户、`active` 且有已发布版本 |
| 校验 | 团队 1-6 名成员、成员不重复、Supervisor 必须指定协调者、pipeline 保留阶段顺序；上限 `maxDepth=2`、`maxWallClockSeconds`、`maxTokensPerRun`；k 成员只读已发布定义 |
| 运行时定义 | forge-runtime 通过内部接口 `GET /internal/v1/agents/{id}/definition`、`/internal/v1/teams/{id}/definition` 读取已发布快照；不直连 `cp` schema，运行开始时把定义冻结进 `rt.run.definition` |
| Run 状态机 | `rt.run` 扩展 `agent_id/mode/input/output/definition/mock/total_tokens/cancel_requested/max_attempts`；`queued → running → succeeded/failed/canceled/expired`，失败/取消后可重新入队 |
| Turn / Step | 新增 `rt.run_turn`、`rt.run_step`：Turn 表示一次 Agent 执行，Step 类型含 `plan/delegation/knowledge/model/synthesis`；记录 agent、状态、尝试次数、输入输出、tokens 与耗时 |
| 检查点 | `rt.run_checkpoint` 每个步骤后保存已完成 step 与成员产出；`POST /runs/{id}:resume` 从最新检查点续跑，已完成的 step 不重复调用模型 |
| 超时与重试 | 步骤级重试（默认 2 次）与租户总墙钟超时；失败写 `run.failed`/`step.failed` 事件和错误码；成员失败只终止该成员，协调者继续汇总并显式列出失败项 |
| 并发与配额 | 有界线程池 + 租户并发闸门（默认 2）；每日运行数上限（默认 100）；超出返回 429 `RUN_CONCURRENCY_QUOTA_EXCEEDED` / `RUN_DAILY_QUOTA_EXCEEDED` / `RUN_QUEUE_FULL` |
| Mock 标注 | 模型网关无密钥时返回 `X-Forge-Mock: true`；运行时把 `rt.run.mock` 置真并在 Step/RunView 返回，控制台显示「Mock 模型（未配置真实模型密钥）」，不冒充真实推理 |
| 多租户与审计 | 新表全部 `ENABLE/FORCE ROW LEVEL SECURITY`，策略按 `forge.tenant_id`；`agent.create/batch_create/update`、`team.create`、`run.create/cancel/resume` 及 `run.succeeded/failed` 系统审计 |
| 控制台 | `/agents` Agent 列表/创建/批量生成/详情；`/teams` 表单式团队编排（拓扑、协调者、成员角色、限额）；`/runs` 运行列表与发起；`/runs/:id` Turn/Step 轨迹、事件、检查点、取消与续跑 |

P4 关键接口：

```text
GET    /api/v1/agent-templates
GET    /api/v1/agents
POST   /api/v1/agents
POST   /api/v1/agents/batch
GET    /api/v1/agents/{agentId}
PATCH  /api/v1/agents/{agentId}
GET    /api/v1/teams
POST   /api/v1/teams
GET    /api/v1/teams/{teamId}
POST   /api/v1/runs
GET    /api/v1/runs?status=&teamId=&page=&pageSize=
GET    /api/v1/runs/{id}
GET    /api/v1/runs/{id}/events
POST   /api/v1/runs/{id}:cancel
POST   /api/v1/runs/{id}:resume
GET    /internal/v1/agents/{agentId}/definition
GET    /internal/v1/teams/{teamId}/definition
```

迁移：`forge-api` 新增 `cp/V4__p4_agent_team.sql`（模板来源、pipeline 成员顺序与 RLS 复核），
`forge-runtime` 新增 `rt/V7__p4_agent_team_run.sql`（Run 扩展、Turn/Step、索引与 RLS）。
运行参数：`forge.run.api-base-url`、`model-timeout-ms`、`core-pool-size/max-pool-size/queue-capacity`、
`max-concurrent-per-tenant`、`max-runs-per-day`、`max-attempts`、`step-attempts`。

与详设的已知偏差：

- Agent 系统提示直接存于 `cp.agent_version.spec.prompt.system`，未落地对象存储的提示词文件；
- 工具只做声明与策略校验，P4 实际执行的是知识库检索（`kbRefs` → `kb.knowledge_base`）；MCP 工具执行与审批已在 P5 补齐；
- Supervisor 成员按顺序执行，`maxConcurrency` 只做校验与记录，未做并行调度；Pipeline 同理；
- 团队仅支持创建/查询，暂不支持编辑成员或画布拖拽；Run 队列与租户并发计数为单实例内存实现，多副本需换 Redis 令牌桶；
- 续跑以 Run 创建时冻结的定义为准，不会自动采用 Agent 新版本。

本地验证：

```bash
make up                 # 依赖 + 编译 + 迁移 + 四个服务
make verify             # 含 P4 Agent/模板批量/团队/Run/Turn/Step/检查点/跨租户断言
make console            # http://localhost:5173，进入 Agent 工作室 / 团队编排 / 运行记录
```

下一步（渠道扩展）：把团队运行接入飞书/企微渠道会话与卡片回执，支持渠道触发的
Supervisor 任务、运行进度推送与人工审批节点；同时补齐工具调用/审批、团队编辑与分布式队列。


## 0. P3 应用生成与一键部署（本次实现）

| 能力 | 实现 |
| --- | --- |
| 应用模型 | `cp.app`、`cp.app_version`、`cp.app_deployment`、`cp.app_trigger`、`cp.app_route`、`cp.app_access_policy`；全部 `ENABLE/FORCE ROW LEVEL SECURITY`，策略为 `tenant_id = current_setting('forge.tenant_id')`，失败关闭 |
| 创建向导 | `GET /api/v1/app-templates` 返回问答助手 / 表单收集 / 工单入口三个模板；`POST /api/v1/apps` 按模板生成 `forge/v1` 定义与 v1 草稿；页面类型 `chat/form/ticket` |
| 能力组合 | Agent 引用校验同租户、`active` 且存在已发布版本；知识库引用属于运行时域，只做格式提示，不伪造存在性；触发器支持 webhook/schedule/channel/event |
| 草稿与版本 | `POST /apps/{id}/versions` 克隆最新版本为下一个草稿，`PUT` 仅允许改 draft；`POST ...:validate` 返回 error/warning；`POST ...:publish` 计算规范化 JSON 的 SHA-256 摘要并冻结版本，旧 published 自动 deprecated |
| 页面渲染 | 服务端渲染无脚本 HTML（内联 CSS），所有用户内容 HTML 转义；问答/工单入口链接到既有控制台能力，表单提交按钮保持禁用并明确「触发器接口未接入」，不内置模型调用 |
| 部署 SPI | `com.forge.spi.app.AppDeploymentDriver`：`deploy/rollback/destroy/health/supports`；产物以 `Map<filename, bytes>` 传入，驱动不依赖页面 schema |
| 本地驱动 | dev/staging：写入 `.run/apps/{tenant}/{app}/v{version}-{deploymentId}/`，启动真实 `python3 -m http.server` 进程，端口 `18100-18199`，轮询 `/health.json` 校验进程、HTTP 状态与应用标记；任一项失败返回 `failed` 并记录日志尾部 |
| K8s 驱动 | prod：生成 ConfigMap、Secret、Deployment、Service、Ingress（host + TLS Secret 注解）与可选 HPA；不连接集群，状态固定为 `rendered`，健康里 `applied=false`，绝不返回 `active` |
| 发布健康检查 | 先写 `deploying`，驱动健康通过后才写 `active` 并切换 `cp.app_route`；未通过写 `failed` + `failureReason`，路由保持上一部署 |
| 失败回退 | 部署失败时检查上一部署健康；不健康则用原产物与原端口重启并再次健康检查，结果写入本次 `health.rollback`；没有上一部署时明确记录不可回退 |
| 回滚 | `POST /deployments/{id}:rollback` 复用上一部署的不可变产物与单元，必要时重启进程，成功后旧记录 `rolled_back`、上一记录 `active`、路由切回；失败返回 409 且不改变当前 active |
| 访问路由 | 每个应用每个环境一条 `cp.app_route`；本地进程只绑定 `127.0.0.1`，对外统一走 `GET /apps/{tenantCode}/{appKey}`，先校验租户与访问策略再代取页面 |
| 访问策略 | visibility `tenant/roles/private` + roles + allowAnonymous；`GET /apps/{id}/access-check` 返回当前身份判定；跨租户访问统一 404，越权 403 |
| 并发与隔离 | 所有 SQL 带 `tenant_id` 并经 RLS；部署记录保留完整 `health/runtime`；应用 key 与版本号唯一约束 |
| 审计 | `app.create`、`app.update`、`app.version.create/update/publish`、`app.deploy`、`app.deployment.promote/rollback`、`app.access.update` 写审计；只记录 ID、状态、环境、驱动与版本，不记录页面正文 |
| 控制台 | 新增「应用」列表、五步创建向导（基础/能力与页面/权限/触发器/确认）、详情页（版本与发布、预览抽屉、部署、回滚、访问设置、路由）、部署历史与失败原因 |

P3 关键接口：

```text
GET    /api/v1/app-templates
GET    /api/v1/apps
POST   /api/v1/apps
GET    /api/v1/apps/{appId}
PATCH  /api/v1/apps/{appId}
POST   /api/v1/apps/{appId}/versions
PUT    /api/v1/apps/{appId}/versions/{version}
POST   /api/v1/apps/{appId}/versions/{version}:validate
POST   /api/v1/apps/{appId}/versions/{version}:publish
GET    /api/v1/apps/{appId}/versions/{version}/preview
GET    /api/v1/apps/{appId}/deployments
POST   /api/v1/apps/{appId}/deployments
GET    /api/v1/apps/{appId}/routes
GET    /api/v1/apps/{appId}/access
PUT    /api/v1/apps/{appId}/access
GET    /api/v1/apps/{appId}/access-check
GET    /api/v1/deployments/{id}
POST   /api/v1/deployments/{id}:promote
POST   /api/v1/deployments/{id}:rollback
GET    /apps/{tenantCode}/{appKey}                 (访问网关，HTML)
GET    /apps/{tenantCode}/{appKey}/health          (生效部署健康)
```

环境与驱动：`forge.app.enabled`、`forge.app.public-base-url`、`forge.app.console-base-url`、
`forge.app.local.run-dir/port-min/port-max/bind-host/python/start-timeout-ms/health-timeout-ms`、
`forge.app.k8s.domain/ingress-class/image/namespace-prefix/container-port`。
dev/staging 固定选 local，prod 固定选 k8s；没有匹配驱动时返回 503 `APP_DRIVER_NOT_AVAILABLE`。

## 0.1 P2 报表与看板

| 能力 | 实现 |
| --- | --- |
| 指标聚合 | 会话量、消息量、兜底/无命中率、反馈好评率、转人工率、工单量/已解决/一次解决率、首次响应与解决时长中位数、首次响应与解决 SLA 达成率、渠道分布、按日趋势、兜底问题 Top 10、差评归因 |
| 筛选口径 | 时间范围按租户时区（默认 `Asia/Shanghai`）自然日，转 UTC 半开区间；渠道 `web` / `feishu`；全部条件在 SQL 层过滤，不在前端或内存二次过滤 |
| 多租户 | 所有查询 `tenant_id = ?` 且经 `TenantJdbc` 设置 `forge.tenant_id`；新表 `rt.report_schedule` / `rt.report_run` 启用 `ENABLE/FORCE ROW LEVEL SECURITY`；不引入 BYPASSRLS |
| 内置模板 | `quality_overview` 质量概览、`session_daily` 日趋势、`ticket_detail` 工单明细、`ticket_breakdown` 工单分布、`ticket_sla` SLA 分析、`channel_summary` 渠道分布、`negative_feedback` 差评明细 |
| 报表查询 | `GET /api/v1/reports/query`，参数 from/to/channel/status/priority/source/type + page/pageSize；列定义与分页信息随结果返回，前端不硬编码列 |
| CSV 导出 | `GET /api/v1/reports/export`，UTF-8 BOM、RFC 4180 转义、中文表头；上限 `max-export-rows`（默认 20000），超限要求缩小范围，不静默截断；导出写审计 |
| 定时报表 | 日/周频率、执行小时、时区、模板、筛选与接收人；日报统计昨天、周报统计过去 7 天；`rt.report_run` 记录 pending/running/succeeded/failed、尝试次数、下次重试、行数与错误 |
| 飞书发送 | 运行时调用 channel-gateway 内部接口，复用 `ch.outbound_message` 与 notify_key 幂等；接收人支持成员（映射 open_id）与群 `chat_id`；未配置/未绑定视为失败并重试 |
| 重试 | 默认最多 3 次，退避 60/300/900 秒；达到上限保留 failed 与错误原因，不伪造成功 |
| 审计 | `report.export`、`report.schedule.create/update/delete`、`report.run.trigger/retry`、系统执行 `report.run.succeeded/failed` 写审计；不含会话正文、CSV 内容或接收人敏感信息 |
| 控制台 | 质量看板接真实接口与 ECharts（趋势、工单、渠道、状态、差评）；新增「报表中心」页（模板、预览、分页、导出、定时任务管理、执行记录） |

P2 关键接口：

```text
GET    /api/v1/analytics/quality?from=&to=&channel=
GET    /api/v1/reports/templates
GET    /api/v1/reports/query?templateKey=&from=&to=&channel=&status=&priority=&source=&type=&page=&pageSize=
GET    /api/v1/reports/export?templateKey=&from=&to=...     (text/csv; attachment)
GET    /api/v1/reports/recipients                           (租户管理员)
GET    /api/v1/reports/schedules?page=&pageSize=
POST   /api/v1/reports/schedules
PUT    /api/v1/reports/schedules/{id}
DELETE /api/v1/reports/schedules/{id}
POST   /api/v1/reports/schedules/{id}:run-now
GET    /api/v1/reports/runs?scheduleId=&status=&page=&pageSize=
GET    /api/v1/reports/runs/{id}
POST   /api/v1/reports/runs/{id}:retry
POST   /internal/v1/reports/schedules:run-due               (外部调度器，按租户触发)
POST   /internal/v1/channel-notifications/report            (渠道网关内部报表推送)
```

权限：质量看板与报表查看给 `tenant_admin` / `tenant_owner` / `operator` / `service_agent` /
`service_supervisor`；定时任务管理与重试仅租户管理员；普通成员返回 403。

## 0.2 P1 知识问答与工单闭环

| 能力 | 实现 |
| --- | --- |
| 知识库 | 创建/列表/详情/删除；可见范围 `tenant` / `admins`；租户隔离 + RLS |
| 文档 | 上传 txt/md（≤5 MB）→ UTF-8 解析 → 段落/标题分块（600 字、80 重叠）→ 批量向量化 → 写入 `kb.document_chunk.embedding`（pgvector 1024 维） |
| 索引维护 | 文档列表（游标分页）、分块预览、重建索引、软删下线 |
| 检索 | `POST /api/v1/knowledge-bases/{id}:query`；SQL 阶段按租户、知识库可见范围、文档状态过滤；返回相似度与片段 |
| 模型网关 | OpenAI 兼容 Provider + 本地 Mock Provider；按别名路由；`OPENAI_API_KEY` 为空时自动 Mock；响应头与状态接口标注 provider/mock |
| 问答 | 检索 → 组装上下文 → 模型流式生成 → 答案 + 引用持久化；无命中时明确兜底不调用模型编造 |
| 转人工 | 问答页「转人工」创建真实工单；服务端按 `sessionId` 抓取最近问答与引用快照，会话 `mode=human` 并回写 `ticket_id` |
| 工单 | `rt.ticket` / `rt.ticket_comment` / `rt.ticket_event` 三表；类型、优先级、状态、来源、处理人、标签、SLA 时限、重开次数；RLS 强制租户隔离 |
| 工单接口 | 创建、列表（队列 + 状态/优先级/类型/来源/处理人筛选 + 游标分页）、详情、统计、指派、状态流转、评论、可指派成员 |
| SLA | 首次响应 P0 30 分 / P1 2 时 / P2 8 时 / P3 24 时；解决 P0 4 时 / P1 8 时 / P2 24 时 / P3 72 时；读取时计算剩余/超时，不落库 |
| 权限 | 普通用户只看/评论自己的工单，可确认解决或重开；坐席（`operator`/`service_agent`）可看全部、领取给自己、流转、内部备注；管理员（`tenant_admin`/`tenant_owner`）可跨人指派与退回队列 |
| 审计 | `ticket.create`、`ticket.assign`、`ticket.status.change`、`ticket.comment.create` 写审计；只记录 ID、状态、可见范围与长度，不记录评论正文 |
| 控制台 | 问答页流式输出、引用抽屉、置信度、反馈、转人工回执；知识库页上传/状态/分块/重建/删除；工单工作台真实筛选分页与领取，详情页指派/流转/评论/事件时间线/空态与权限说明 |

关键接口：

```text
GET    /api/v1/knowledge-bases
POST   /api/v1/knowledge-bases
GET    /api/v1/knowledge-bases/{id}
DELETE /api/v1/knowledge-bases/{id}
POST   /api/v1/knowledge-bases/{id}:query
GET    /api/v1/knowledge-bases/{id}/documents?pageSize=&pageToken=
POST   /api/v1/documents                       (multipart: kbId, file)
GET    /api/v1/documents/{id}                  (含分块预览)
DELETE /api/v1/documents/{id}
POST   /api/v1/documents/{id}:reindex
POST   /api/v1/sessions
GET    /api/v1/sessions?pageSize=
GET    /api/v1/sessions/{id}
PATCH  /api/v1/sessions/{id}
DELETE /api/v1/sessions/{id}
GET    /api/v1/sessions/{id}/messages
POST   /api/v1/sessions/{id}/messages          (Accept: text/event-stream 或 application/json)
POST   /api/v1/messages/{id}/feedback
GET    /api/v1/ask/gateway-status              (控制台 Mock/真实模型标注)
POST   /api/v1/tickets                         (支持 sessionId 转人工)
GET    /api/v1/tickets?queue=&status=&priority=&type=&source=&pageSize=&pageToken=&sort=
GET    /api/v1/tickets/stats
GET    /api/v1/tickets/assignees               (坐席/管理员)
GET    /api/v1/tickets/{id}
POST   /api/v1/tickets/{id}:assign
POST   /api/v1/tickets/{id}:transition
POST   /api/v1/tickets/{id}/comments
GET    /internal/v1/members                    (forge-api 内部成员目录)
```

SSE 事件顺序：`run.started` → `retrieval.completed` → `text.delta`（多次）→ `text.done`（答案落库后）
→ `run.completed`；失败时发送 `run.failed`。答案与引用持久化成功后才发 `text.done`，断线不会留下半条答案。

## 1. 模块结构

```
forge-bom/                依赖版本统一管理
forge-common/             租户上下文、错误模型、ULID/UUIDv7、审计注解、RLS 拦截器、Web 过滤器
forge-contracts/          API DTO、审计事件、事件信封
forge-plugins/
  forge-plugin-spi/       模型/检索/工具/渠道/沙箱/执行引擎/应用部署驱动 SPI
forge-api/                控制面（Spring MVC）：租户、功能开关、审计查询、应用平台与部署驱动
forge-runtime/            数据面（Spring WebFlux）：知识库摄取/检索、问答会话、SSE 流式、反馈
forge-model-gateway/      模型网关（Spring WebFlux）：OpenAI 兼容接口 + Mock Provider + Embeddings
forge-channel-gateway/    渠道网关（Spring WebFlux）：Webhook 501 骨架 + /channels/health
forge-console/            React 19 + Vite 6 控制台（Ant Design / TanStack Query / ECharts）
deploy/compose/           本地 PostgreSQL(pgvector) / Redis / MinIO
tools/                    依赖等待、迁移、启动、停止、冒烟验证脚本
```

服务间只允许依赖 `forge-common`、`forge-contracts`、`forge-plugin-spi`，由
`ArchitectureTest` 守护（ArchUnit）。

## 2. 环境要求

| 依赖 | 版本 | 说明 |
| --- | --- | --- |
| JDK | 21 | Maven 编译与运行 |
| Maven | 3.9+ | 仓库自带 `./mvnw`，可执行 `make MVN=./mvnw build` |
| Docker + Compose v2 | 最新稳定版 | 仅用于本地 PostgreSQL / Redis / MinIO |
| Node.js / npm | 20+ / 10+ | 仅前端控制台（`forge-console`） |
| Bash / curl | 任意 | `make` 脚本与冒烟验证 |

## 3. 一条命令启动

```bash
make up
```

执行顺序：`docker compose up` 拉起依赖 → `mvn package` → 四个服务依次执行 Flyway 迁移
→ 后台启动四个服务 → 等待健康检查通过。

常用命令：

| 命令 | 作用 |
| --- | --- |
| `make deps` | 只启动 PostgreSQL / Redis / MinIO，并等待端口就绪 |
| `make build` | 编译打包四个服务 |
| `make migrate` | 以 migrate-only 模式执行全部 schema 迁移（含本地种子） |
| `make run` | 后台启动四个服务（local profile，日志在 `.run/`） |
| `make verify` | 冒烟验证：健康、租户隔离、审计、模型网关，以及 P1 知识库摄取/检索/SSE 问答/反馈 |
| `make console` | 启动前端控制台（首次自动 `npm ci`，Vite 默认 5173） |
| `make console-build` | 前端生产构建（`tsc -b && vite build`） |
| `make console-check` | 前端 lint + 单测 + 构建 |
| `make down` | 停止服务并关闭依赖 |
| `make test` | 单元测试（Testcontainers 用例默认跳过） |

> `make migrate` / `make run` 使用 `target/` 下的可执行 jar，需要先 `make build`；
> `make migrate` 与 `make run` 已声明对 `build` 的依赖。
> 服务本身也配置了启动时自动迁移，重复执行迁移是幂等的。

### 手工分步启动

```bash
make deps
make build
make migrate
make run
make verify
```

停止：`make down`。查看日志：`tail -f .run/forge-api.log`。

### 前端控制台（forge-console）

```bash
make console
# 等价手工命令
cd forge-console && npm install && npm run dev
```

打开 <http://localhost:5173>。开发态通过 Vite 代理访问后端，无需修改 CORS：

| 前端路径 | 代理目标 | 说明 |
| --- | --- | --- |
| `/api/v1/sessions/**`、`/api/v1/messages/**` | `http://localhost:8082` | forge-runtime 会话与问答 |
| `/api/v1/knowledge-bases/**`、`/api/v1/documents/**` | `http://localhost:8082` | forge-runtime 知识库 |
| `/api/v1/ask/**` | `http://localhost:8082` | 网关状态标注 |
| `/api/v1/tickets/**` | `http://localhost:8082` | forge-runtime 工单 |
| 其他 `/api/**`、`/actuator/**` | `http://localhost:8081` | forge-api |
| `/channels/**` | `http://localhost:8084` | forge-channel-gateway |

代理目标可用 `VITE_FORGE_API_TARGET` / `VITE_FORGE_RUNTIME_TARGET` / `VITE_FORGE_CHANNEL_TARGET` 覆盖；若前端独立部署，
可设置 `VITE_FORGE_API_BASE` / `VITE_FORGE_CHANNEL_BASE` 直连后端，并在 forge-api 增加 CORS 白名单。

控制台通过真实登录建立会话：本地环境使用租户编码 + 邮箱 + 密码（仅 `local` 开放），
其他环境走 OIDC 授权码 + PKCE。登录成功后由后端下发 `HttpOnly + SameSite=Lax` 会话 Cookie
（`forge_session`），写请求额外携带可读 CSRF Cookie `forge_csrf` 对应的 `X-CSRF-Token` 请求头；
接口不再信任 `X-Forge-*` 身份头。未登录访问业务接口返回 `401`，角色不足返回 `403`。

已接真实接口：`GET /api/v1/me`、`GET/PATCH /api/v1/tenants/{id}`、`GET/PUT/DELETE /api/v1/feature-flags`、
`GET /api/v1/audit-logs`、`GET /channels/health`，P1 全部知识库/文档/会话/问答/反馈接口，
以及工单创建/列表/统计/详情/指派/流转/评论接口。质量看板仍显示明确空状态，不展示伪造的成功数据。

前端质量检查：

```bash
cd forge-console
npm run lint && npm test && npm run build
```

## 4. 端口与入口

| 服务 | 端口 | 健康检查 | 说明 |
| --- | --- | --- | --- |
| forge-api | 8081 | `/actuator/health` | 控制面 CRUD 与审计查询 |
| forge-runtime | 8082 | `/actuator/health` | 知识库摄取/检索、会话、SSE 问答 |
| forge-model-gateway | 8083 | `/actuator/health` | `/v1/models`、`/v1/chat/completions`、`/v1/embeddings`、`/v1/gateway/status` |
| forge-channel-gateway | 8084 | `/channels/health` | 渠道 Webhook 501 骨架 |
| forge-console | 5173 | Vite 页面 | 控制台开发服务器（`make console`） |
| PostgreSQL | 5432 | `pg_isready` | 数据库 `forge` |
| Redis | 6379 | `PING` | 限流/会话缓存（M1 起使用） |
| MinIO | 9000 / 9001 | `/minio/health/live` | S3 兼容对象存储与控制台 |

所有服务均暴露 `/actuator/health/{liveness,readiness}`、`/actuator/prometheus`、`/actuator/info`。

## 5. 快速体验

本地默认租户为种子租户 `demo`（`018f0000-0000-7000-8000-000000000001`），种子账号见
`forge-api/src/main/resources/db/seed/V903__local_auth_seed.sql`（统一密码 `Forge@12345`，仅本地加载）：
管理员 `admin@demo.local`、员工 `employee@demo.local`、坐席 `agent@demo.local` 等。
账号密码登录只在 `local` 环境开放（`forge.auth.local-login-enabled`），其他环境必须走 OIDC。

```bash
# 本地登录：写入 HttpOnly 会话 Cookie（forge_session）与可读 CSRF Cookie（forge_csrf）
curl -s -c /tmp/forge.cookies -X POST localhost:8081/api/v1/auth/local/login \
  -H 'Content-Type: application/json' \
  -d '{"tenantCode":"demo","email":"admin@demo.local","password":"Forge@12345"}'
CSRF=$(awk '$6 == "forge_csrf" {print $7}' /tmp/forge.cookies)

# 当前身份（未登录返回 401）
curl -s -b /tmp/forge.cookies localhost:8081/api/v1/me

# 写入功能开关（写请求必须携带 CSRF 头，会落审计）
curl -s -b /tmp/forge.cookies -X PUT localhost:8081/api/v1/feature-flags/app.platform.enabled \
  -H "X-CSRF-Token: ${CSRF}" -H 'Content-Type: application/json' \
  -d '{"enabled":false,"config":{"source":"readme"}}'

# 查询审计
curl -s -b /tmp/forge.cookies 'localhost:8081/api/v1/audit-logs?action=feature.flag.update'

# 登出（同样需要 CSRF 头；登出后旧会话立即失效）
curl -s -b /tmp/forge.cookies -X POST localhost:8081/api/v1/auth/logout -H "X-CSRF-Token: ${CSRF}"

# 模型网关（非流式 / 流式 / 向量化）
curl -s localhost:8083/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -d '{"model":"forge-standard","messages":[{"role":"user","content":"你好"}]}'

curl -N localhost:8083/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -d '{"model":"forge-standard","stream":true,"messages":[{"role":"user","content":"你好"}]}'

curl -s localhost:8083/v1/embeddings \
  -H 'Content-Type: application/json' \
  -d '{"model":"forge-embedding","input":["年假怎么算"]}'

# P1：创建知识库 → 上传文档 → 检索 → 问答（复用上面的登录 Cookie 与 CSRF；写操作需要管理员角色）
AGENT_ID='018f0000-0000-7000-8000-000000000102'
KB_ID=$(curl -s -X POST localhost:8082/api/v1/knowledge-bases \
  -b /tmp/forge.cookies -H "X-CSRF-Token: ${CSRF}" -H 'Content-Type: application/json' \
  -d '{"name":"人事制度库","visibility":"tenant"}' \
  | grep -o '"id":"[^"]*"' | head -1 | cut -d'"' -f4)

printf '# 年假制度\n\n入职满一年后享有带薪年假，满 1 年 5 天，满 5 年 10 天。\n' > /tmp/leave.md
curl -s -X POST localhost:8082/api/v1/documents \
  -b /tmp/forge.cookies -H "X-CSRF-Token: ${CSRF}" \
  -F "kbId=${KB_ID}" -F 'file=@/tmp/leave.md;type=text/markdown'

curl -s -X POST "localhost:8082/api/v1/knowledge-bases/${KB_ID}:query" \
  -b /tmp/forge.cookies -H "X-CSRF-Token: ${CSRF}" -H 'Content-Type: application/json' \
  -d '{"query":"入职多久有年假","topK":3}'

# 非流式问答；返回 messageId、answer、citations、confidence
curl -s -X POST localhost:8082/api/v1/sessions \
  -b /tmp/forge.cookies -H "X-CSRF-Token: ${CSRF}" -H 'Content-Type: application/json' -d '{}'
# 将返回的会话 id 填入 SESSION_ID
curl -s -X POST "localhost:8082/api/v1/sessions/${SESSION_ID}/messages" \
  -b /tmp/forge.cookies -H "X-CSRF-Token: ${CSRF}" -H 'Content-Type: application/json' \
  -H 'Accept: application/json' -d '{"content":"入职多久有年假？"}'

# SSE 流式问答
curl -N -X POST "localhost:8082/api/v1/sessions/${SESSION_ID}/messages" \
  -b /tmp/forge.cookies -H "X-CSRF-Token: ${CSRF}" -H 'Content-Type: application/json' \
  -H 'Accept: text/event-stream' -d '{"content":"年假没休完怎么办？"}'

# 转人工：用上面的 SESSION_ID 创建工单（服务端自动带入会话与引用）
TICKET_ID=$(curl -s -X POST localhost:8082/api/v1/tickets \
  -b /tmp/forge.cookies -H "X-CSRF-Token: ${CSRF}" -H 'Content-Type: application/json' \
  -d "{\"sessionId\":\"${SESSION_ID}\",\"type\":\"consult\",\"description\":\"需要人工跟进\"}" \
  | grep -o '"id":"[^"]*"' | head -1 | cut -d'"' -f4)

# 工单工作台 / 详情（坐席或管理员）
curl -s -b /tmp/forge.cookies "localhost:8082/api/v1/tickets?queue=all&pageSize=20"
curl -s -b /tmp/forge.cookies "localhost:8082/api/v1/tickets/${TICKET_ID}"

# 指派给演示坐席（管理员可跨人指派；坐席只能指派给自己）
curl -s -X POST "localhost:8082/api/v1/tickets/${TICKET_ID}:assign" \
  -b /tmp/forge.cookies -H "X-CSRF-Token: ${CSRF}" -H 'Content-Type: application/json' \
  -d "{\"assigneeId\":\"${AGENT_ID}\"}"
curl -s -X POST "localhost:8082/api/v1/tickets/${TICKET_ID}:transition" \
  -b /tmp/forge.cookies -H "X-CSRF-Token: ${CSRF}" -H 'Content-Type: application/json' \
  -d '{"status":"resolved","note":"已答复"}'
curl -s -X POST "localhost:8082/api/v1/tickets/${TICKET_ID}/comments" \
  -b /tmp/forge.cookies -H "X-CSRF-Token: ${CSRF}" -H 'Content-Type: application/json' \
  -d '{"body":"已电话确认","visibility":"internal"}'

# 前端控制台（另开终端，阻塞进程）
make console
# 浏览器打开 http://localhost:5173
```

> 未配置 `OPENAI_API_KEY` 时，问答与向量化均走本地 Mock Provider；控制台顶部会显示橙色
> 「Mock 模型」标签，答案文本也会带 Mock 标识。检索、引用、会话与审计仍走真实数据库链路。

错误响应统一为 `application/problem+json`，包含 `code`、`traceId` 与字段级 `errors`：

```json
{
  "type": "https://forge.example.com/errors/not-found",
  "title": "Not found",
  "status": 404,
  "detail": "租户不存在",
  "instance": "/api/v1/tenants/...",
  "code": "TENANT_NOT_FOUND",
  "traceId": "...",
  "errors": []
}
```

## 6. 配置

配置项统一以 `forge.*` 开头，启动时校验：`forge.auth.mode=dev`（仅模型网关内部联调）和
`forge.auth.local-login-enabled=true` 都只允许 `forge.env=local`，否则启动失败；非本地环境
必须配置 `FORGE_SESSION_SIGNING_KEY`，会话 Cookie 自动带 `Secure`。常用环境变量：

| 变量 | 默认值 | 作用 |
| --- | --- | --- |
| `FORGE_ENV` | `local` | 环境标识；非 local 禁用本地登录并强制 OIDC + Secure Cookie |
| `FORGE_AUTH_MODE` | `local` | `local` / `oidc`（非 local 环境必须为 `oidc`） |
| `FORGE_LOCAL_LOGIN_ENABLED` | local profile `true`，其他 `false` | 本地账号密码登录开关，非 local 开启会启动失败 |
| `FORGE_SESSION_SIGNING_KEY` | 空（local 使用开发默认值） | 会话 JWT HS256 签名密钥，非 local 必填 |
| `FORGE_SESSION_ISSUER` / `FORGE_SESSION_AUDIENCE` | `forge` / `forge-platform` | 会话 JWT 校验方 |
| `FORGE_OIDC_ENABLED` / `_ISSUER` / `_CLIENT_ID` / `_CLIENT_SECRET` / `_REDIRECT_URI` | `false` / 空 | OIDC 授权码 + PKCE 登录配置 |
| `FORGE_DB_URL` | `jdbc:postgresql://localhost:5432/forge` | 数据库地址 |
| `FORGE_DB_USER` / `FORGE_DB_PASSWORD` | 按服务区分 | 每个服务使用独立角色 |
| `FORGE_REDIS_HOST` / `FORGE_REDIS_PORT` | `localhost` / `6379` | Redis |
| `FORGE_INTERNAL_TOKEN` | `local-internal-token` | `/internal/**` 服务令牌 |
| `FORGE_MOCK_ENABLED` | `true` | 是否启用 Mock 模型 |
| `FORGE_MOCK_DELAY_MS` | `0` | 流式/非流式模拟延迟 |
| `FORGE_MOCK_ERROR_RATE` | `0.0` | 模拟供应商错误概率 |
| `OPENAI_API_KEY` | 空 | 留空则全部别名走 Mock；填写后启用 OpenAI 兼容 Provider |
| `OPENAI_BASE_URL` | `https://api.openai.com/v1` | 可指向 vLLM / Ollama / 企业网关 |
| `OPENAI_CHAT_MODEL` | `gpt-4.1-mini` | chat 别名实际调用的模型 |
| `OPENAI_EMBEDDING_MODEL` | `text-embedding-3-small` | 向量模型，请求会带 `dimensions=1024` |
| `FORGE_EMBEDDING_DIMENSION` | `1024` | 必须与 `kb.document_chunk.embedding` 维度一致 |
| `FORGE_MODEL_FALLBACK_TO_MOCK` | `false` | 真实供应商失败时是否显式降级 Mock（生产建议 false） |
| `FORGE_KNOWLEDGE_MAX_UPLOAD_BYTES` | `5242880` | 单文档上传上限（5 MB） |
| `FORGE_KNOWLEDGE_CHUNK_SIZE` / `_OVERLAP` | `600` / `80` | 分块大小与重叠字符数 |
| `FORGE_KNOWLEDGE_MIN_SCORE` | `0.12` | 检索最低余弦相似度，低于该值的片段不进入上下文 |
| `FORGE_AUDIT_CLIENT_ENABLED` | `true` | 运行时是否通过内部接口写审计 |
| `FORGE_API_URL` | `http://localhost:8081` | 运行时调用审计与成员目录内部接口的地址 |
| `FORGE_MEMBER_DIRECTORY_TIMEOUT_MS` | `2000` | 成员目录读取超时；失败只影响显示名与选人列表 |
| `FORGE_TRACING_ENABLED` | `false` | OTel 链路（M0 默认关闭） |
| `FORGE_APP_PLATFORM_ENABLED` | `true` | 应用平台开关；关闭后 dev/staging/prod 均无可用驱动 |
| `FORGE_APP_PUBLIC_BASE_URL` | `http://localhost:8081` | 访问 URL 前缀；本地驱动返回 `{base}/apps/{tenant}/{app}` |
| `FORGE_CONSOLE_BASE_URL` | `http://localhost:5173` | 应用入口页跳转问答/工单控制台的地址 |
| `FORGE_APP_RUN_DIR` | `.run/apps` | 本地静态产物与 K8s 清单目录 |
| `FORGE_APP_PORT_MIN` / `_MAX` | `18100` / `18199` | 本地进程端口区间 |
| `FORGE_APP_BIND_HOST` | `127.0.0.1` | 本地进程绑定地址，只允许本机访问 |
| `FORGE_APP_PYTHON` | `python3` | 本地驱动启动静态服务器的解释器 |
| `FORGE_APP_K8S_DOMAIN` | `apps.forge.example.com` | K8s Ingress 域名后缀 |
| `FORGE_APP_K8S_IMAGE` | `ghcr.io/forge/app-runtime:0.1.0` | K8s Deployment 镜像（仅清单，未下发） |

本地数据库角色与密码见 `deploy/compose/postgres/init/01-init-schemas.sql`，仅用于本地；
生产必须由密钥管理注入。

## 7. 数据库、迁移与 RLS

- 每个服务只迁移自己拥有的 schema，独立 `flyway_schema_history`：
  - forge-api：`cp`、`audit`（local profile 额外加载 `db/seed`）
  - forge-runtime：`rt`、`kb`
  - forge-channel-gateway：`ch`
  - forge-model-gateway：`gw`
- 迁移文件位置：`<service>/src/main/resources/db/migration/<schema>/`。
- 所有含 `tenant_id` 的业务表启用 `ENABLE/FORCE ROW LEVEL SECURITY`，策略为
  `tenant_id = current_setting('forge.tenant_id', true)::uuid`；`cp.tenant` 使用
  `id = current_setting(...)`。未设置租户时查询返回空、写入被拒绝（失败关闭）。
- MyBatis 语句由 `TenantRlsInterceptor` 在事务内注入租户；JdbcTemplate（审计）由
  `TenantRlsSupport` 显式注入。**所有租户数据访问必须带事务**，否则直接报错。
- P1 运行时的 JDBC 访问统一走 `TenantJdbc`：在同一事务内设置 `forge.tenant_id`，
  跨 boundedElastic 线程也不会丢失租户上下文；知识库/文档/会话/消息全部启用 RLS。
- 审计日志只允许追加：迁移中撤销了应用角色对 `audit.audit_log` 的 UPDATE/DELETE。
- 分区表已创建 2026-12 至 2027-02 的月分区；自动分区维护任务尚未实现（见第 10 节）。

当前迁移统计：6 个 schema、13 个 Flyway 迁移文件 + 3 个本地种子（P1 新增 `rt.session_message`、
kb 文档列/索引，以及工单 `rt.ticket` / `rt.ticket_comment` / `rt.ticket_event` 与
`rt.session.ticket_id/mode`；P2 新增 `rt.session_message.fallback`、`rt.report_schedule`、
`rt.report_run` 与报表索引；P3 新增 `cp.app*` 六张应用平台表）、全库 73 条 RLS 策略
（P2 新增 2 条，P3 新增 6 条）。
另外把 `audit` 基线版本从 V2 调整为 V1000：cp 与 audit 共用 api 的 Flyway 历史表，
原 cp V2 与 audit V2 会在启动时触发 “Found more than one migration with version 2”，
调整后 `make migrate` 可在空库一次跑通。

报表相关 RLS：`rt.report_schedule` 与 `rt.report_run` 均 `ENABLE/FORCE`，策略仍为
`tenant_id = current_setting('forge.tenant_id', true)::uuid`；调度器按配置租户逐租户执行，
不使用 BYPASSRLS，也不提供跨租户扫描 SQL。

## 8. 审计设计

- 控制器写方法标注 `@Audited(action, resourceType, resourceIdArg)`，`AuditAspect` 在成功/
  失败后同步写入。
- 每个租户一条哈希链：`chain_head` 行锁 + 自增 `seq`，`hash = SHA-256(prev_hash + 规范化
  JSON)`；可离线校验是否被篡改。
- 审计内容只含动作、资源、结果、IP、UA、requestId、traceId 与耗时摘要，不含正文、
  令牌或密钥。
- 认证与越权审计：`auth.login`（成功）、`auth.login.failed`（错误密码/停用/未开通/state 失效）、
  `auth.logout`、`authz.denied`（角色不足与 CSRF 失败）；邮箱脱敏、不记录密码、令牌或 Cookie。
- 其他服务通过 `POST /internal/v1/audit/events`（`X-Forge-Internal-Token` + `X-Forge-Tenant`）
  批量写入；审计 schema 归 forge-api 所有。
- P1 运行时已接入该内部接口（`AuditClient`，异步、失败只告警不回滚业务）。写操作审计动作：
  `knowledge.base.create/delete`、`document.upload/reindex/delete`、`ask.session.create/delete`、
  `ask.message.send`、`ask.feedback.submit`、`ticket.create`、`ticket.assign`、
  `ticket.status.change`、`ticket.comment.create`；审计内容只含资源 ID、分块数、置信度、耗时、
  工单状态与评论可见范围/长度等摘要，不记录问题、答案、评论正文与文档正文。
- P2 报表审计：`report.export`（模板、区间、渠道、行数）、`report.schedule.create/update/delete`、
  `report.run.trigger/retry` 由控制台用户触发；定时执行以 `actorType=system` 写入
  `report.run.succeeded/failed`（模板、尝试次数、是否重试、错误摘要）。不记录 CSV 内容、
  接收人 open_id 与会话正文。
- P3 应用审计：`app.create`、`app.update`、`app.version.create/update/publish`、`app.deploy`、
  `app.deployment.promote/rollback`、`app.access.update` 由控制面 `@Audited` 同步写入；
  只记录应用/版本/部署 ID、环境、驱动、状态与失败摘要，不记录页面正文或访问令牌。
- 审计失败不会回滚业务，但会记录 ERROR 日志与 `forge_audit_write_failures_total` 指标；
  Outbox 重试在 M1 实现。

## 9. 验证结果（本地实测）

- `mvn test`：79 个用例通过（ArchUnit 3、审计哈希链 2、Mock Embedding 3、分块 4、提示词/置信度 2、
  工单 SLA 4、工单状态机/权限 6、P2 报表时间范围/周期/CSV/摘要 14、渠道网关 33，
  P3 应用校验/渲染/K8s 清单/本地驱动失败语义 8）。本轮在本机 Temurin 21 + Maven 3.9.9 上实测
  `BUILD SUCCESS`。
- `forge-console`：`npm run lint` 0 error（stylelint 通过）、`npm test` 20 个用例通过、
  `npm run build` 通过；ECharts 独立 vendor chunk。
- 数据库：在本机 PostgreSQL 17 + pgvector 上执行全部 Flyway 迁移，
  `rt.flyway_schema_history` V1–V6 全部 `success=t`，`cp` V1/V2/V3 全部 `success=t`；
  `cp.app*` 六张表均为 `rowsecurity=t`、`forcerowsecurity=t`；全库 73 条 RLS 策略
  （P3 新增 6 条）。P3 迁移为 `cp` V3 `p3 app platform`。
- `tools/verify.sh`：本机真实四服务 + PostgreSQL 上 **PASS=83 FAIL=0**，覆盖 P0/P1/P2 既有链路、
  P3 模板/应用创建、草稿校验、发布、dev 本地真实进程部署、访问网关版本头、访问策略 403/200、
  v2 部署与回滚、回滚重启已停止单元、prod K8s 清单 `rendered`、跨租户 404、归档与五类 P3 审计。
- P3 专项实测（本机无 Docker/K8s）：
  - dev 部署真实启动 `python3 -m http.server`（18100），`health.json` 返回 200 且应用标记匹配，
    记录 `status=active`、`health.healthy=true`、`runtime.pid/port`；通过
    `GET /apps/demo/{key}` 取到 HTML 且响应头 `X-Forge-App-Version: 1`。
  - 将访问策略改为 `roles=[service_agent]` 后，`member` 身份请求返回 403，`service_agent`
    返回 200；改回 `tenant` 后恢复。
  - v2 部署后 kill v1 进程，再回滚 v2：驱动在原端口重启 v1 产物并健康检查通过，旧记录
    `rolled_back`、路由版本头回到 1，说明回滚不是只改数据库状态。
  - 端口耗尽专项：以单端口区间 18150-18150 启动第二个 api 实例，v1 成功后 v2 部署返回
    `status=failed`、`failureReason=本地端口区间无可用端口`、`health.rollback.restored=true`、
    `action=previous_still_healthy`，路由与访问仍为 v1，未伪造成功。
  - prod 部署返回 `status=rendered`、`driver=k8s`、`health.applied=false`，清单文件真实落盘
    `Deployment/Service/Ingress/ConfigMap/Secret`，并明确提示未连接集群。
  - 跨租户读取应用返回 404；`app.create`、`app.version.publish`、`app.deploy`、
    `app.deployment.rollback`、`app.access.update` 均写入审计。
- P2 专项实测：
  - 真实调用问答接口创建会话并提交差评后，看板返回 `sessionCount=1`、`messageCount=2`、
    `fallbackRate=1.0`、`negativeFeedback=1`、`positiveRate=0`，与数据库一致；删除会话后
    会话、消息、反馈同时从指标中排除。
  - 将定时任务 `next_run_at` 置为过去并调用内部调度接口，返回 `created=1`；run 记录
    `period=昨天`、`status=failed`、`attempt=1`、`nextRetryAt=+60s`、`error=channel_not_configured`
    （本机未配置飞书应用，未伪造送达）；再次触发后 `attempt=2`、退避 300 秒。
  - 导出 `quality_overview` 返回 `Content-Type: text/csv;charset=UTF-8`、附件文件名与 UTF-8 BOM，
    中文表头和真实数值正确。
  - 控制台质量看板与报表中心在 1500px 视口截图确认：统计卡为真实数字、ECharts 趋势/渠道/工单图
    正常渲染；报表中心可切换模板（工单明细列变化）、切换定时任务标签、显示失败执行记录，无 500。
- P1 既有验证保留：工单迁移与 RLS 专项、工单端到端、OpenAI 兼容 Provider 假上游、SSE 断线不落半条答案。
  注意：本开发环境没有 Docker，未执行 Compose 版 `make deps`；`make verify` 脚本已在本机
  PostgreSQL 17 + 四服务上完整跑通。

复现（无 Docker 时）：

```bash
# 准备 PostgreSQL：建库 forge，执行 deploy/compose/postgres/init/01-init-schemas.sql
# 准备 Redis：本地 6379
make build && make migrate && make run && make verify
```

有 Docker 时：`make deps && make build && make migrate && make run && make verify`

## 10. 与架构文档的偏差与未完成项

| 项目 | 现状 | 计划 |
| --- | --- | --- |
| IAM / OIDC | 已实现会话 Cookie 鉴权、CSRF 双提交、本地登录（仅 local）、OIDC 授权码 + PKCE 与角色 RBAC；用户仍按租户存储，单账号跨租户切换未实现；OIDC 登录流程仅单测覆盖，未接真实 IdP；登出吊销在 forge-api 即时生效，runtime/channel 仍按 JWT 过期时间失效 | 接入真实 IdP 联调；共享会话吊销（Redis）；权限点细化与租户切换 |
| 租户创建 | 只有 seed 的 demo 租户；创建/删除需平台管理员，未开放 API | M1 提供平台管理员接口与双人审批 |
| 部署 SPI | 07 文档的 `AppRuntimeProvisioner` 只有接口与空实现；P3 新增 `AppDeploymentDriver`（产物字节 + 驱动返回 health/runtime），删除 `NoopAppRuntimeProvisioner`，旧接口保留但不再注册 Bean | 架构师确认后把 07 文档 SPI 改为 `AppDeploymentDriver` |
| 应用部署（K8s） | prod 驱动只生成 Deployment/Service/Ingress/ConfigMap/Secret/HPA 清单，不连接集群、不下发；状态为 `rendered`，健康 `applied=false`，不计为发布成功；Ingress 默认关闭 TLS 重定向，TLS Secret 需由 cert-manager/运维创建后启用 | 接入集群凭据与 K8s Client 后执行 apply、readiness 与自动回滚 |
| 应用运行时 | 本地驱动用 `python3 -m http.server` 托管无脚本静态页，进程只绑定 `127.0.0.1`；无 TLS、无限流、无独立配额 | 生产改为共享应用运行时 + Ingress/网关；本地仅用于开发验证 |
| 页面能力 | 只渲染 chat/form/ticket 入口页；问答和工单通过链接跳转既有控制台，表单提交按钮禁用，不内置模型调用或任意 JS | 引入页面 DSL/组件渲染器与安全 iframe 后补齐交互 |
| 触发器 | 发布时写入 `cp.app_trigger` 并校验结构；Webhook 接收、HMAC 校验、定时调度与渠道注册未实现 | 接入统一 Webhook 入口、限流与签名校验，复用现有调度器 |
| Agent 引用 | 直接查 `cp.agent` 校验同租户、active、存在 published 版本；当前没有 Agent 管理页，演示租户无 Agent 时不能绑定 | Agent 工作室落地后从真实目录选择 |
| 知识库引用 | `kb` schema 归 forge-runtime 所有，控制面只做格式提示，不跨服务校验存在性 | 增加运行时内部校验接口，或由架构师确认跨域契约 |
| 应用删除 | 只提供归档 `PATCH status=archived`，不物理删除版本/部署产物 | 增加保留期与清理任务 |
| 部署并发 | 部署同步执行并占用数据库事务，本地健康检查最长 10 秒；无分布式锁，同一应用并发部署最后写入者生效 | 改为异步任务 + 应用级锁 + 部署队列 |
| 访问控制 | 策略判定与 `/apps/{tenant}/{app}` 网关已真实生效；`/apps/**` 当前统一要求登录会话，匿名访问策略暂未放开 | 按应用匿名策略放行并补匿名会话 |
| 回滚保留 | 旧部署单元在成功部署后保留进程用于快速回滚，不做自动回收；多次发布可能累积本地进程 | 增加回滚窗口与进程回收策略 |
| Agent 运行时 | 已实现问答最小闭环（检索→上下文→模型→引用）；工具调用循环、Run 状态机与审批仍未实现 | M3 |
| 渠道 | 仅 501 骨架与 SPI | M6 |
| 知识格式 | P1 仅 txt/md，同步摄取；PDF/Word/网页与 OCR 未支持 | P2 引入解析器与异步任务 |
| 知识 ACL | 仅 `tenant` / `admins` 两级可见范围；用户组、部门、文档级 ACL 未实现 | IAM 完成后补齐，仍保持 SQL 阶段过滤 |
| 原文存储 | 暂存 `kb.document.content` 文本列以便重建索引 | 接入 MinIO 后迁移，DB 只留元数据 |
| 会话状态 | 消息落 `rt.session_message`，未接入 agentscope 状态仓库；无 `Last-Event-ID` 断线续传 | M3 与运行时状态统一 |
| 引用校验 | 以系统提示词约束 + 检索片段为准，未做 EX-03 引用一致性校验 | P2 增加引用对齐与无依据检测 |
| 模型计量 | 网关未写 `gw.usage_record`、无配额与成本看板 | M4 计量与限流 |
| 真实模型 | OpenAI 兼容 Provider 已用本地假上游验证路由/流式/embeddings；尚未用真实 OpenAI 或企业网关密钥联调；Mock 全链路已跑通 | 用企业网关密钥联调并压测 |
| 摄取失败 | `kb.ingestion_job` 记录 queued/running/succeeded/failed；同步失败不自动重试 | P2 队列化 + 退避重试 |
| 审计 | 运行时已调用内部审计接口；失败写请求未统一记录 | M1 Outbox + 失败审计 |
| 工单归属 | 08 文档尚未定义工单表；本轮落在 `rt` schema（与会话同域，便于携带上下文），未新建服务 | 与架构师确认后回写 08 文档，必要时迁到独立 `ticket` schema/服务 |
| 工单审批 | `pending_approval` 状态已预留，但审批单、快照与审批人校验未实现，接口不允许进入该状态 | P1.5 按 3.5/7.3 接入审批中心 |
| AI 摘要/建议回复 | 详情页保留面板但明确「未接入」，不生成模拟摘要 | 接入模型与检索后补齐 |
| 工单状态机 | P1 简化：`pending` → `in_progress` → `resolved`/`pending_confirm` → `closed`；重开 7 日限制已实现；SLA 暂停/恢复、48h 自动确认未实现 | 与状态机文档对齐并补定时任务 |
| SLA | 首次响应/解决时限按优先级固定；不做工作日历、暂停与升级 | 租户级 SLA 配置 + 定时升级 |
| 工单去重 | 未实现 24h 相似工单提示与追加 | P1.5 加相似度召回与合并 |
| 自动分派 | 创建后进入待处理队列，不做规则分派 | 触发器/分派规则接入后实现 |
| 手工建单 | 后端支持坐席/管理员无会话建单，控制台暂未开放入口 | 工作台增加手工建单弹窗 |
| 成员目录 | 运行时经 `GET /internal/v1/members` 读取 `cp.user`，该内部接口未写入 08 文档 | 与架构师确认后补文档 |
| 飞书渠道 | 仅 501 骨架；渠道转工单、回执卡与进展通知未实现 | M6 飞书自建应用接入后复用本工单接口 |
| 对象存储 | Compose 已拉起 MinIO，服务尚未读写 | M3 产物与知识库接入 |
| 分区维护 | 仅手工创建 3 个月分区 | 增加定时任务或 pg_partman |
| 审计投递 | forge-api 同步 JDBC 写入；运行时经内部批量接口异步写入，失败只告警 | M1 Outbox + 重试与校验任务 |
| 日志 | 文本日志 + traceId/tenantId MDC | 后续切换 JSON 编码 |
| 追踪 | OTel 依赖已引入但默认关闭 | 接入 OTLP Collector 后开启 |
| 插件模块 | 只创建 `forge-plugin-spi`；`forge-plugin-model/tool/channel` 待首个真实适配器出现时创建 | M2/M5/M6 |
| 镜像 | 未配置 Jib/CI | 部署阶段补充 |
| 文档表结构偏差 | `cp.team_member` 增加 `tenant_id` 以满足 RLS 规则；07 文档的 `cp.app*` 已在 P3 迁移，并新增 `cp.app_route` / `cp.app_access_policy`（文档原 `cp.app_permission` 未单独建表，权限内嵌版本 spec + 独立策略表） | 与架构师确认后回写 07/08 文档 |
| 报表分页 | 报表查询使用 `page/pageSize`（offset），便于报表页码与总数展示；与 08 文档通用接口的游标分页不同，已限制 `pageSize ≤ 200` 且导出上限 20000 行 | 需要超大结果集时改键集分页 |
| 定时任务租户发现 | RLS 下运行时不能跨租户扫描，调度器只遍历 `forge.report.scheduler.tenant-ids`；生产由外部调度器按租户调用内部接口 | 平台任务编排接入后由平台按租户触发 |
| 飞书报表内容 | 推送摘要文本 + 控制台链接，不直接发 CSV 附件（channel-gateway 尚无飞书文件上传） | 接入飞书文件上传后发送 CSV |
| 定时报表时间范围 | 日报固定昨天、周报过去 7 天；不支持「本月」等自定义周期 | 增加 cron/周期表达式 |
| SLA 口径 | 首次响应与解决 SLA 未扣除挂起时长，也没有工作日历；解决 SLA 分母为已解决工单 | 增加 SLA 暂停/恢复与工作日历 |
| 成本指标 | 模型网关未写 `gw.usage_record`，看板不展示成本，避免展示未经核对的数据 | M4 计量后接入 |
| 报表结果存储 | 只存 run 元数据与摘要，不存完整 CSV；下载时按参数重新查询，保证数据不副本扩散 | 大报表可落对象存储并签名下载 |

## 11. 下一步

1. 用真实模型密钥联调 OpenAI 兼容 Provider，验证 1024 维 embedding、流式增量与错误降级开关。
2. 摄取异步化：上传只登记 `ingestion_job`，由 worker 解析/向量化，失败退避重试；支持 PDF/Word/网页。
3. 引用一致性（EX-03）：校验答案中的 `[n]` 是否对应真实片段，无依据结论降级为兜底并提示。
4. 补齐知识 ACL：用户组/部门/文档级 ACL，继续在 SQL 阶段过滤，不把过滤放到前端。
5. 网关计量：写 `gw.usage_record`、按租户配额与限流，控制台增加模型用量看板。
6. IAM/OIDC：接入真实企业 IdP 联调；会话吊销下沉到 Redis 让 runtime/channel 即时失效；补充权限点与租户切换。
7. 飞书渠道：复用本工单接口实现群聊/单聊「提工单」、工单回执卡与状态进展通知；渠道身份映射后
   `source=feishu_dm/feishu_group`，工单上下文记录群名与消息链接。
8. 工单 P1.5：审批单与内容快照、AI 摘要/建议回复、24h 去重、自动分派与 SLA 暂停/升级。
9. 控制台质量看板与工单指标口径；引用支持跳转原文页；SSE 支持断线续传。
10. P2 后续：模型成本看板（`gw.usage_record`）、报表模板参数化列/分组、飞书 CSV 附件、
    报表订阅按角色/用户组展开、定时任务分布式锁与错过补偿。
11. P3 后续（集群）：接入 K8s Client 执行清单 apply，读取 Deployment readiness 回写健康；
    接入 dev/staging/prod 晋级与蓝绿/金丝雀切流。
12. P3 后续（触发器）：统一 Webhook 入口 + HMAC 校验 + 限流，定时触发器复用 P2 调度器，
    渠道触发器注册到 channel-gateway。
13. P3 后续（页面）：页面 DSL/组件渲染器与安全 iframe，表单提交与问答真正跑在应用运行时内；
    应用级配额、日志与使用量分析。
14. P3 后续（运维）：部署异步化、应用级分布式锁、旧部署进程/产物回收与保留期策略。

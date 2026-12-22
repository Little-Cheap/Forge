# Forge 本地完整验收指南

> 适用代码：`develop` 分支（P0–P5 已落地）。
> 本文命令以仓库内 `Makefile`、`tools/run-local.sh`、`tools/migrate.sh`、`tools/verify.sh` 与 `forge-console/package.json` 为准。
> 验收原则：所有结果必须来自真实数据库、真实服务进程或明确失败/空态；不得把 Mock 输出、K8s 清单渲染或未配置的外部渠道当作真实成功。

---

## 1. 环境与版本要求

| 依赖 | 版本要求 | 用途与说明 |
| --- | --- | --- |
| JDK | 21 | 四个后端服务编译与运行（`pom.xml` 设置 `java.version=21`） |
| Maven | 3.9+ | 构建与单测；仓库自带 `./mvnw`。`Makefile` 默认 `MVN ?= mvn`，本机没有 `mvn` 时使用 `make MVN=./mvnw ...` |
| Docker + Docker Compose v2 | 最新稳定版 | 启动本地 PostgreSQL（`pgvector/pgvector:pg16`）、Redis（`redis:7.2-alpine`）、MinIO |
| Node.js / npm | 20+ / 10+ | 仅运行 `forge-console`（React 19 + Vite 6） |
| Python 3 | 3.x（仅标准库） | `tools/mock-mcp-server/server.py`、`tools/verify.sh` 的 JSON/签名辅助脚本、P3 本地应用驱动的 `python3 -m http.server` |
| Bash / curl | 任意 | `make`、`tools/*.sh` 与手工接口验证 |
| 浏览器 | 现代 Chromium/Firefox | 控制台手工验收 |

### 1.1 默认端口

| 端口 | 组件 | 地址 |
| --- | --- | --- |
| 5432 | PostgreSQL | `127.0.0.1:5432`，库 `forge`，管理员 `forge_admin / forge_admin_local` |
| 6379 | Redis | `127.0.0.1:6379` |
| 9000 / 9001 | MinIO S3 / Console | `127.0.0.1:9000` / `127.0.0.1:9001` |
| 8081 | forge-api（控制面） | `http://localhost:8081`，健康检查 `/actuator/health` |
| 8082 | forge-runtime（数据面） | `http://localhost:8082`，健康检查 `/actuator/health` |
| 8083 | forge-model-gateway | `http://localhost:8083`，模型列表 `/v1/models` |
| 8084 | forge-channel-gateway | `http://localhost:8084`，健康检查 `/channels/health` |
| 5173 | forge-console（Vite） | `http://localhost:5173` |
| 18100–18199 | P3 本地应用静态单元 | 仅绑定 `127.0.0.1`，由 `forge-api` 分配 |
| 19090 | Mock MCP Server | `http://127.0.0.1:19090`，Bearer Token `mock-token` |

### 1.2 可选环境变量（本地默认值即可跑通）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `FORGE_LOCAL_LOGIN_ENABLED` | `local` profile 下为 `true` | 非 local 环境默认禁用本地密码登录 |
| `FORGE_INTERNAL_TOKEN` | `local-internal-token` | `/internal/**` 服务间令牌；手工调用内部接口时必须携带 |
| `OPENAI_API_KEY` | 空 | 为空时模型网关走 Mock Provider，并在控制台/响应中显式标注 |
| `FORGE_MCP_MASTER_KEY` | 空（local 使用开发密钥） | MCP/工作流 Webhook 凭据 AES-256-GCM 加密主密钥；非 local 环境未配置会启动失败 |
| `FORGE_CHANNEL_ENCRYPTION_KEY` | `local-dev-only-change-me` | 飞书/企微渠道凭据加密密钥；生产必须替换 |
| `FORGE_APP_PUBLIC_BASE_URL` | `http://localhost:8081` | P3 访问网关 URL 前缀；控制台访问应用时建议保持与控制台相同主机名 |
| `FORGE_REPORT_SCHEDULER_TENANTS` / `FORGE_WORKFLOW_SCHEDULER_TENANTS` | demo 租户 UUID | 定时报表/定时流程轮询的租户列表，默认 `018f0000-0000-7000-8000-000000000001` |

---

## 2. 启动、迁移与验证命令

### 2.1 一条命令拉起后端全栈

```bash
make up
```

`make up` 依次执行：`docker compose up -d`（PostgreSQL/Redis/MinIO）→ `./tools/wait-deps.sh` 等待 5432/6379/9000 → `mvn -q -DskipTests package` 构建四个服务 → `./tools/migrate.sh` 执行迁移（含 local 种子）→ `./tools/run-local.sh` 后台启动四个服务并等待健康检查。

本机没有全局 `mvn` 时：

```bash
make MVN=./mvnw up
```

### 2.2 分步命令（与 Makefile / tools 脚本一致）

```bash
make deps       # 启动 PostgreSQL / Redis / MinIO，并等待端口就绪
make build      # 编译并打包 forge-api / forge-runtime / forge-model-gateway / forge-channel-gateway
make migrate    # 等价于 make build 后执行 ./tools/migrate.sh（Flyway migrate-only，含本地种子）
make run        # 等价于 make build 后执行 ./tools/run-local.sh（local profile 后台启动四个服务）
```

也可以直接调用脚本（**需先 `make build` 生成 `target/*.jar`**）：

```bash
./tools/migrate.sh
./tools/run-local.sh
```

说明：

- `./tools/migrate.sh` 使用各服务自身的 Flyway 配置，以 `--spring.profiles.active=local --forge.migrate-only=true` 依次迁移 `cp/audit/rt/kb/ch/gw` 并加载 `forge-api` 的 `db/seed` 本地种子。
- `./tools/run-local.sh` 后台启动四个 jar，日志在 `.run/forge-api.log`、`.run/forge-runtime.log`、`.run/forge-model-gateway.log`、`.run/forge-channel-gateway.log`，PID 记录在 `.run/pids`。
- 重复执行迁移是幂等的；服务启动时也会执行 Flyway 校验/迁移。

### 2.3 启动控制台

```bash
make console
```

首次运行会自动执行 `npm ci`，随后启动 Vite：`http://localhost:5173`。
Vite 代理规则：`/api/v1/sessions|messages|knowledge-bases|documents|ask|tickets|analytics|reports|runs|workflow-runs|approvals|tool-invocations` → `http://localhost:8082`；`/api/v1/channel-apps`、`/channels` → `http://localhost:8084`；其余 `/api`、`/actuator` → `http://localhost:8081`。

前端质量检查与构建：

```bash
make console-check   # npm ci + npm run lint + npm test + npm run build
make console-build   # npm ci + npm run build
```

### 2.4 健康检查

```bash
curl -fsS http://127.0.0.1:8081/actuator/health
curl -fsS http://127.0.0.1:8082/actuator/health
curl -fsS http://127.0.0.1:8083/v1/models
curl -fsS http://127.0.0.1:8084/channels/health
```

### 2.5 自动化验收

后端运行后执行：

```bash
make verify
```

- 等价于 `./tools/verify.sh`，脚本会检查四个服务健康、登录鉴权/CSRF/RBAC/租户隔离、审计、Mock 模型，以及 P1–P5 全链路。
- 若 `http://127.0.0.1:19090/health` 未启动，脚本会自动用 `python3 tools/mock-mcp-server/server.py` 启动 Mock MCP，并在结束时关闭；也可以另开终端 `make mock-mcp` 手动启动。
- 脚本使用 `admin@demo.local`、`employee@demo.local`、`agent@demo.local`、`agent2@demo.local`、`agent3@demo.local`、`admin@other.local` 六个本地账号执行真实 HTTP 请求，创建临时数据并在结束时尽力清理。
- 期望结果：末尾输出 `== 结果：PASS=<数量> FAIL=0 ==`；任何失败都应先修复，不应通过修改断言或跳过步骤“伪造通过”。

后端单元测试与前端检查：

```bash
make test            # 等价于 mvn test（使用 ./mvnw 时：make MVN=./mvnw test）
make console-check
```

### 2.6 停止与清理

```bash
make down            # 停止四个服务、清理本地应用静态服务器，并关闭依赖容器
make clean           # 清理 Maven target 与 .run 目录
```

如需彻底重置本地数据库与对象存储数据（会删除所有本地数据）：

```bash
docker compose -f deploy/compose/docker-compose.yml down -v
make up
```

---

## 3. 本地登录账号与角色

控制台登录地址：`http://localhost:5173/login`。
登录接口：`POST /api/v1/auth/local/login`，请求体 `{"tenantCode":"demo","email":"...","password":"Forge@12345"}`。
本地账号仅在 `local` profile 且加载 `db/seed` 后存在；统一密码为 `Forge@12345`。

| 租户 | 账号 | 密码 | 角色 | 建议用途 |
| --- | --- | --- | --- | --- |
| `demo` | `admin@demo.local` | `Forge@12345` | `tenant_admin`、`channel_admin`、`tenant_owner`、`agent_developer`、`tool_admin` | 管理员全流程验收、配置、发布、审批队列查看 |
| `demo` | `agent@demo.local` | `Forge@12345` | `operator`、`service_agent` | 工单坐席处理、应用角色访问、发起运行 |
| `demo` | `agent2@demo.local` | `Forge@12345` | `operator`、`approver` | 审批人甲（高风险四眼审批第一位）、工单坐席 |
| `demo` | `agent3@demo.local` | `Forge@12345` | `approver` | 审批人乙（高风险四眼审批第二位） |
| `demo` | `employee@demo.local` | `Forge@12345` | `member` | 普通成员：仅自己的问答/工单；无管理权限 |
| `other` | `admin@other.local` | `Forge@12345` | `tenant_admin`、`tenant_owner`、`agent_developer`、`tool_admin`、`channel_admin` | 跨租户隔离验证 |
| `other` | `member@other.local` | `Forge@12345` | `member` | 其他租户普通成员 |

权限说明：

- 租户信息、功能开关：仅 `tenant_owner` / `tenant_admin`。
- 渠道配置：`tenant_owner` / `tenant_admin` / `channel_admin`。
- 审计日志：`tenant_owner` / `tenant_admin` / `auditor`。
- 质量看板与报表：`tenant_admin` / `tenant_owner` / `operator` / `service_agent` / `service_supervisor`；定时报表管理与重试仅租户管理员。
- 审批决策：需要审批角色（`approver`，或按流程节点配置的角色）；发起人不能自批，高风险默认 2 名不同审批人。
- 前端路由守卫只做入口控制，最终权限以服务端返回 401/403/404 为准。

---

## 4. 分模块验收清单

> 编号说明：每行是一个独立验收项。控制台路径均指 `http://localhost:5173` 下的页面路由；`make verify` 已覆盖的项目仍建议按“操作路径”手工复核界面与空态/失败态。

### 4.1 P0 地基与 RLS（10 项）

| 编号 | 验收项 | 操作路径 | 预期结果 |
| --- | --- | --- | --- |
| P0-01 | 本地依赖与四服务健康 | `make up` 后执行 2.4 节四条 `curl`；浏览器打开 `http://localhost:5173` | 四条健康检查均返回成功；`/v1/models` 含 `forge-standard`；控制台进入登录页无 5xx |
| P0-02 | 本地登录与会话建立 | `/login` 选择租户 `demo`，输入 `admin@demo.local / Forge@12345` 登录；另用错误密码尝试；未登录直接访问 `/api/v1/me` | 正确账号进入 `/ask` 且顶部显示当前用户；错误密码返回 401；未登录 `/api/v1/me` 返回 401 |
| P0-03 | 角色与越权拦截 | 用 `employee@demo.local` 登录：访问 `/settings/feature-flags`、`/settings/audit`；直接 `GET /api/v1/audit-logs`、`PATCH /api/v1/tenants/018f0000-0000-7000-8000-000000000001`；再伪造请求头 `X-Forge-Roles: tenant_admin,tenant_owner` 访问审计 | 管理页面显示无权/不可见；接口返回 403；伪造角色头仍返回 403；`/api/v1/me` 仅返回 `["member"]` |
| P0-04 | CSRF 双提交与登出失效 | 使用管理员会话（Cookie + `forge_csrf`）：不带 `X-CSRF-Token` 执行 `PUT /api/v1/feature-flags/verify.flag`；再带错误 Token 请求；最后带正确 Token 调用 `POST /api/v1/auth/logout`，然后用旧 Cookie 访问 `/api/v1/me` | 前两次写请求均 403；登出返回 204；登出后旧会话访问 `/api/v1/me` 返回 401；审计可查到 `auth.login`、`auth.login.failed`、`auth.logout`、`authz.denied` |
| P0-05 | 租户隔离与数据层 RLS | 管理员登录后访问 `GET /api/v1/tenants/018f0000-0000-7000-8000-0000000000ff`；携带 `X-Forge-Tenant: 018f0000-0000-7000-8000-0000000000ff` 访问 `/api/v1/me`；执行：`docker compose -f deploy/compose/docker-compose.yml exec postgres psql -U forge_api -d forge -c "select count(*) from cp.tenant;"`，再执行带 `set_config('forge.tenant_id','018f0000-0000-7000-8000-000000000001',false)` 的查询 | 跨租户读取返回 404；伪造租户头不改变会话租户（仍为 `demo`）；未设置 `forge.tenant_id` 时 `cp.tenant` 计数为 0，设置 demo 租户后计数 ≥1 |
| P0-06 | 租户信息与功能开关 | 管理员进入 `/settings/tenant` 修改租户名称并保存；进入 `/settings/feature-flags` 新建开关（Key 如 `acceptance.flag`，状态开启，配置填合法 JSON 对象），刷新页面 | 租户信息保存成功并持久化；开关出现在列表且刷新后仍存在；对应写操作写入审计 |
| P0-07 | 审计日志查询 | 管理员进入 `/settings/audit`，按动作筛选 `auth.login`、`feature.flag.update`；点击一条记录查看详情 | 能查到真实登录与配置写操作记录；详情包含 `seq`、操作人、资源、结果与时间；`member`/`service_agent` 访问返回 403 或页面无权 |
| P0-08 | 模型网关 Mock / 真实标注 | 执行 `curl -s http://127.0.0.1:8083/v1/gateway/status`、`curl -s http://127.0.0.1:8083/v1/models`；请求 `POST /v1/chat/completions`（非流式与 `stream:true`）、`POST /v1/embeddings`；打开 `/ask` 观察页面顶部标签 | 未配置 `OPENAI_API_KEY` 时状态与页面明确标注 Mock；配置后标注真实 Provider；chat 返回 `choices`、流式返回 `data:` 事件、embedding 返回 1024 维向量；不会把 Mock 冒充真实推理 |
| P0-09 | 内部接口令牌与租户头 | 执行 `curl -i http://127.0.0.1:8081/internal/v1/members`；再带 `X-Forge-Internal-Token: local-internal-token` 但无 `X-Forge-Tenant`；最后同时带 `X-Forge-Tenant: 018f0000-0000-7000-8000-000000000001` | 无令牌返回 401；有令牌缺租户头返回 400；令牌与租户头齐全返回 200 且仅返回该租户成员 |
| P0-10 | 迁移幂等与本地种子 | 连续执行两次 `make migrate`；检查 `.run/` 日志；查询 `cp.tenant` 与 `cp."user"` | 两次迁移均成功且无重复键错误；`demo` 与 `other` 租户、7 个本地账号及角色绑定存在；`make verify` 中登录账号准备全部通过 |

### 4.2 P1 问答 / 知识库 / 工单 / 飞书（14 项）

| 编号 | 验收项 | 操作路径 | 预期结果 |
| --- | --- | --- | --- |
| P1-01 | 创建知识库 | 管理员进入 `/knowledge`，点击「新建知识库」，填写名称（如“验收知识库”）、用途说明、可见范围 `tenant`，提交 | 列表出现新知识库并显示数量；刷新后仍存在；可见范围标签正确（`tenant` 为全员可见，`admins` 为仅管理员可见） |
| P1-02 | 上传并解析 txt/md 文档 | 选中知识库，点击「上传 txt/md」，上传含“年假制度”的 `.md` 文件；点击文档「查看」打开分块预览 | 文档状态变为 `ready`，分块数 >0；分块预览显示真实切分片段；无解析错误；超过 5 MB 或非 txt/md 会被拒绝 |
| P1-03 | 重建索引与删除文档 | 在文档行点击「重建索引」；完成后点击删除并确认；再删除测试知识库 | 重建后状态仍为 `ready` 且分块可查看；删除后列表移除；操作不残留跨租户数据 |
| P1-04 | 知识问答与引用 | 进入 `/ask`，点击「新会话」，提问“入职多久有年假？”；等待回答完成，打开「引用」抽屉 | 返回基于上传文档的回答并带 `[n]` 引用；引用抽屉展示文档标题、片段、知识库名与相似度；引用与答案来自真实检索 |
| P1-05 | 无依据兜底不编造 | 在 `/ask` 提问知识库中不存在的问题（如“公司股票期权行权价是多少？”） | 回答明确说明无可靠依据/触发兜底，`fallback` 为真；不返回伪造引用或虚构制度条款 |
| P1-06 | SSE 流式与 Mock 标注 | 在 `/ask` 发送问题，观察答案逐步输出；页面顶部查看模型标签；`curl -s http://127.0.0.1:8082/api/v1/ask/gateway-status` | 答案流式增量展示，完成后落库；顶部标签显示「Mock 模型」或「真实模型」及 provider；网关状态与标签一致 |
| P1-07 | 会话持久化与答案反馈 | 刷新 `/ask`，从「最近会话」重新打开刚才会话；对一条回答点击「有帮助」；再对另一条点击「哪里不满意？」并选择原因 | 会话与消息刷新后仍存在；反馈成功写入并显示“已反馈”；重新加载后反馈状态保留 |
| P1-08 | 问答转人工创建工单 | 完成至少一轮问答后点击「转人工」，选择工单类型、填写补充说明，点击「提交工单」；再点击回执进入工单详情 | 成功创建真实工单并返回 `ticketNo`；工单详情「来源会话」展示该会话问答与引用快照；会话被标记转人工并关联工单 |
| P1-09 | 工单工作台筛选与权限 | 管理员或坐席进入 `/service/tickets`，按状态/优先级/类型/来源筛选；切换 `employee@demo.local` 进入同一页面；用 employee 会话调用 `GET /api/v1/tickets?queue=all` | 坐席/管理员可查看队列与筛选结果、统计数字来自真实聚合；普通成员仅看到自己提交的工单并提示普通用户视图；成员访问全部队列返回 403 |
| P1-10 | 工单指派、流转与 7 日重开 | 管理员在工单详情点击「指派工单」选择 `agent@demo.local`；用 `agent@demo.local` 依次执行标记解决、关闭；关闭后 7 日内执行重开（回到 `in_progress`） | 指派后状态为 `in_progress` 且处理人正确；流转后状态依次为 `resolved`、`closed`；7 日内重开成功且 `reopenCount=1`；超出 7 日重开被拒绝 |
| P1-11 | 工单评论、内部备注与时间线 | 在工单详情提交公开评论；用坐席账号提交内部备注；查看处理记录与操作时间线 | 公开评论与内部备注按可见范围落库并展示；时间线记录创建、指派、流转、评论事件；内部备注不对普通用户暴露 |
| P1-12 | 知识库与工单跨租户隔离 | 用 `admin@other.local` 登录控制台查看知识库/工单列表；直接访问 demo 租户的知识库 ID、工单 ID 接口 | other 租户列表不包含 demo 数据；直接读取 demo 资源返回 404；不因角色相同而越权 |
| P1-13 | 飞书渠道配置、权限与掩码 | 管理员或 `channel_admin` 进入 `/settings/channels` 的「飞书」页签；未配置时查看状态与回调地址；填写 App ID / App Secret / Encrypt Key / Verification Token / 回调地址前缀等并点击「保存配置」；刷新页面查看凭据展示；用 `employee@demo.local` 访问 `/settings/channels` | 页面仅管理员/渠道管理员可进入；未配置时状态为「未配置」且禁用项明确；回调地址展示 `/channels/feishu/{tenantId}/feishu/events`；保存后密钥只返回掩码/“已配置”，不返回明文；保存写审计；普通成员被拒绝 |
| P1-14 | 飞书连接自检、测试发送与回调 | 配置真实飞书自建应用凭据后，在飞书页签点击「连接自检」；在「测试发送」填写 `open_id` 或 `chat_id` 点击「发送测试」；在飞书后台把回调地址配置为页面展示的 URL 并触发 URL 校验/事件 | 未配置凭据时自检/发送按钮禁用或后端明确拒绝，不伪造成功；配置真实凭据后自检通过并展示检查明细，测试发送返回真实 `providerMessageId`；回调 URL 校验通过，合法事件验签/解密后 ACK 并落库去重，非法签名被拒绝（无公网入口时可用 `make test` 中渠道单测验证协议与去重） |

### 4.3 P2 报表与定时（8 项）

| 编号 | 验收项 | 操作路径 | 预期结果 |
| --- | --- | --- | --- |
| P2-01 | 质量看板真实聚合与权限 | 管理员/坐席进入 `/analytics/quality`，选择时间范围与渠道筛选；切换 `employee@demo.local` 访问该页面或请求 `GET /api/v1/analytics/quality?from=...&to=...` | 页面展示概览、趋势、渠道分布、工单状态、知识缺口榜、差评归因等真实聚合数据；筛选条件在 SQL 层生效；普通成员被拒绝（页面无权或 403） |
| P2-02 | 看板导出 CSV 与审计 | 在质量看板点击「导出 CSV」；到 `/settings/audit` 按 `report.export` 筛选 | 下载到 CSV 文件且内容为当前筛选范围指标概览；审计记录 `report.export` 写入 |
| P2-03 | 报表中心内置模板 | 进入 `/analytics/reports`，查看左侧「内置模板」 | 展示 7 个模板：质量概览 `quality_overview`、会话与消息日趋势 `session_daily`、工单明细 `ticket_detail`、工单分布 `ticket_breakdown`、工单 SLA 分析 `ticket_sla`、渠道分布 `channel_summary`、差评明细 `negative_feedback` |
| P2-04 | 参数化查询、分页与校验 | 选择模板与时间范围，设置渠道/状态/优先级/来源/类型筛选并翻页；再请求 `GET /api/v1/reports/query?templateKey=no_such_template` | 返回列定义、分页信息与真实数据，筛选与分页在服务端生效；未知模板返回 400；`pageSize` 超过上限被限制/拒绝（默认最大 200） |
| P2-05 | 报表 CSV 导出 | 在报表预览区点击「导出 CSV」 | 下载文件为 `text/csv`、UTF-8 BOM、中文表头、RFC 4180 转义；导出范围受 `max-export-rows`（默认 20000）限制，超限提示缩小范围而非静默截断；写审计 |
| P2-06 | 定时报表创建、列表与删除 | 管理员在报表预览点击「保存为定时任务」或进入「定时任务」点击「新建定时报表」，填写名称、模板、频率（日/周）、执行小时、时区、接收人（需租户成员）与可选飞书群 ID，保存；在列表中编辑、删除 | 保存后出现在「定时任务」列表；日/周参数与时区正确保存；非管理员无法管理（按钮禁用/403）；删除返回 204 并从列表移除 |
| P2-07 | 立即执行与执行记录 | 在定时任务行点击立即执行（或调用 `POST /api/v1/reports/schedules/{id}:run-now`）；查看「执行记录」与 `GET /api/v1/reports/runs?scheduleId=...`；对失败记录尝试重试 | 生成真实执行记录，状态为 `succeeded` 或 `failed`，带 `attempt`、时间、行数/错误原因；未绑定飞书身份或渠道未配置时明确失败并记录错误，不伪造成功；失败记录可重试且审计可查 |
| P2-08 | 定时调度领取与跨租户隔离 | 调用 `curl -s -X POST http://127.0.0.1:8082/internal/v1/reports/schedules:run-due -H "X-Forge-Internal-Token: local-internal-token" -H "X-Forge-Tenant: 018f0000-0000-7000-8000-000000000001"`；用 `admin@other.local` 读取 demo 定时任务详情 | 内部接口返回 202 与 `created` 计数（仅处理该租户到期任务）；默认调度器只轮询 `FORGE_REPORT_SCHEDULER_TENANTS` 配置的租户；跨租户读取定时任务返回 404 |

### 4.4 P3 应用生成与部署（10 项）

| 编号 | 验收项 | 操作路径 | 预期结果 |
| --- | --- | --- | --- |
| P3-01 | 应用模板列表 | 管理员进入 `/apps`，点击「创建应用」，在向导第 2 步查看「创建模板」选项 | 返回并展示 `qa_assistant`（问答助手）、`form_intake`（表单收集）、`ticket_entry`（工单入口）三个模板 |
| P3-02 | 创建应用并生成 v1 草稿 | 按五步向导填写应用 Key（如 `acceptance-app`）、名称、描述，选择模板与页面类型、可见范围/角色/触发器，确认提交 | 创建成功并提示生成 v1 草稿；跳转或可在列表打开详情；详情「生命周期与能力」显示版本、页面、环境、可见范围、触发器 |
| P3-03 | 版本校验与预览 | 在应用详情「版本与发布」对 v1 点击校验；点击预览打开预览抽屉 | 校验返回 `valid=true`（如有错误/警告逐项展示）；预览以沙箱 iframe 展示无脚本 HTML，用户内容已转义；表单提交按钮禁用并说明触发器接口未接入 |
| P3-04 | 发布版本与旧版本废弃 | 对 v1 点击「发布」并确认；后续创建并发布 v2 后查看版本列表 | 发布后版本状态为 `published` 并冻结摘要；新版本发布后旧 published 自动标记 `deprecated`；发布操作写审计 |
| P3-05 | dev 本地部署与访问网关 | 在详情点击「一键部署」，选择环境 `dev` 与已发布版本，点击「开始部署」；部署成功后打开返回的访问地址；访问 `{accessUrl}/health` | 部署记录状态为 `active`、`healthy=true`；页面通过 `GET /apps/{tenantCode}/{appKey}` 返回 200 且响应头含 `X-Forge-App-Version`；`/health` 返回 `active`；本地静态进程由 `python3 -m http.server` 托管在 18100–18199 并仅绑定 `127.0.0.1` |
| P3-06 | 访问策略与角色控制 | 在详情「访问设置」将可见范围设为 `roles`、角色选 `service_agent` 并保存；用 `employee@demo.local` 访问应用地址；用 `agent@demo.local` 访问；恢复为 `tenant` 并点击访问检查 | 普通成员被拒绝（403）；坐席可访问（200）；恢复后同租户成员可访问；`GET /apps/{id}/access-check` 返回当前身份判定；策略变更写审计且立即生效 |
| P3-07 | 新建版本 v2 并切流 | 在详情点击「新建版本」，填写变更说明创建 v2 草稿；发布 v2；再次「一键部署」选择 `dev` + v2；访问应用地址查看响应头 | 创建 v2 草稿克隆上一版本内容；发布后部署状态为 `active`；访问网关返回 `X-Forge-App-Version: 2`，路由切到 v2 |
| P3-08 | 回滚到上一版本 | 在「部署与回滚」历史中对当前部署点击「回滚到上一版本」并确认；重新访问应用地址查看响应头；若原 v1 进程被停止，回滚应真实重启该单元 | 当前部署变为 `rolled_back`，上一部署恢复 `active`，路由切回 v1（响应头版本为 1）；必要时应重启上一部署的静态进程且健康检查通过；失败返回 409 且不改变当前 active |
| P3-09 | prod K8s 清单渲染（不假报成功） | 对已发布版本执行「一键部署」，环境选择 `prod`；查看部署记录与 `.run/apps` 下产物 | 返回 `status=rendered`、`driver=k8s`、`health.applied=false`，**不得返回 `active`**；`.run/apps` 下生成 `k8s-bundle/k8s/deployment.yaml` 等 Deployment/Service/Ingress/ConfigMap/Secret 清单 |
| P3-10 | 归档、跨租户与审计 | 在应用列表/详情将测试应用状态改为归档（`PATCH /api/v1/apps/{id}` `{"status":"archived"}`）；用 `admin@other.local` 读取该应用；在审计日志筛选 `app.create`、`app.version.publish`、`app.deploy`、`app.deployment.rollback`、`app.access.update` | 归档成功且不物理删除版本/产物；跨租户读取返回 404；上述写操作均可在审计日志查到且不记录页面正文 |

### 4.5 P4 多智能体与企微（10 项）

| 编号 | 验收项 | 操作路径 | 预期结果 |
| --- | --- | --- | --- |
| P4-01 | 创建 Agent 并发布 v1 | 进入 `/agents`，点击「新建 Agent」，可选模板并填写 Key、名称、模型别名、可见范围、最大轮次、系统提示、工具引用、知识库 key、可管理角色，提交 | 提示「Agent 已创建并发布 v1」；列表出现该 Agent；详情弹窗展示 Key、模型别名、版本 v1、工具、知识库、最大轮次与超时；创建写审计 |
| P4-02 | 模板驱动批量生成 | 在 `/agents` 点击「模板批量生成」，选择模板、数量 2、Key 前缀、名称前缀，提交 | 按固定模板生成 2 个 Agent，Key 为 `前缀-序号`；数量超出 1–10 或非法前缀被拒绝；不生成无约束随机定义 |
| P4-03 | 创建团队（Supervisor / Pipeline 校验） | 进入 `/teams`，点击「新建团队」，选择拓扑 `Supervisor` 并指定协调者与 1–6 名成员（角色/子任务/委派/并发），设置汇总策略、总超时与 Token 上限；再尝试创建 `Pipeline` 团队；尝试提交重复成员或缺少协调者的 Supervisor | Supervisor 与 Pipeline 均可创建成功并展示成员；成员必须同租户、`active` 且有已发布版本；重复成员、缺少协调者、超过 6 名成员等被校验拒绝并返回明确错误 |
| P4-04 | 发起运行（单 Agent / 团队） | 进入 `/runs`，点击「发起运行」，选择执行目标「团队」或「单 Agent」，选择目标并填写运行目标，点击「入队执行」 | 返回 202 并入队，跳转/出现在运行记录列表；状态按 `queued → running → succeeded/failed/canceled/expired` 推进；超出租户并发/每日配额或队列满返回明确 429 错误码，不静默丢弃 |
| P4-05 | Supervisor 运行与追踪 | 在 `/runs` 打开刚创建的 Supervisor 团队运行详情 | 运行成功；「运行追踪」展示 Turn/Step 轨迹（`plan`、成员执行、`synthesis` 等）；可展开查看检查点、事件与输出；运行记录显示轮次/步骤、尝试次数、Token 与耗时；若使用 Mock 模型明确显示 Mock 标注 |
| P4-06 | Pipeline 运行与顺序执行 | 使用 Pipeline 团队发起运行并打开详情 | 运行成功；Turn/Step 按成员顺序阶段执行，顺序与团队配置一致；输出包含各阶段结果 |
| P4-07 | 取消运行、续跑与失败显式化 | 发起一个运行，在详情点击「取消运行」；对失败或取消的运行点击「从检查点续跑」；观察失败运行的错误信息与事件 | 取消请求生效并最终进入 `canceled`；失败/取消（非成功）运行可续跑，从最新检查点恢复且已完成步骤不重复调用模型；失败原因与错误码显式展示，不伪造成功 |
| P4-08 | 跨租户隔离与输入校验 | 用 `admin@other.local` 读取 demo 租户的 Run 详情；用 demo 管理员请求非法团队（重复成员、空成员、协调者不在成员中） | 跨租户读取 Run 返回 404；非法团队定义返回 400/409 并说明字段错误；不产生越权数据 |
| P4-09 | 企微渠道配置、权限与掩码 | 管理员或 `channel_admin` 进入 `/settings/channels` 的「企业微信」页签；未配置时查看状态与回调地址；填写 CorpID、AgentId、应用 Secret、回调 Token、EncodingAESKey、回调地址前缀、机器人名称、默认 Agent、未绑定策略、自动绑定、新群授权、允许的群 ChatId 等并点击「保存配置」 | 仅管理员/渠道管理员可进入；未配置时状态为「未配置」；回调地址展示 `/channels/wecom/{tenantId}/wecom/events`；保存后密钥/Token/EncodingAESKey 只显示掩码或“已配置”，不返回明文；保存写审计；缺少 `FORGE_CHANNEL_ENCRYPTION_KEY` 时禁用保存并提示 |
| P4-10 | 企微自检、测试发送与回调接入 | 配置真实企业微信自建应用凭据后点击「连接自检」；在「测试发送」填写 `userid` 或 `chatid`、格式（文本/Markdown/模板卡片）、文案并点击「发送测试」；在企业微信后台配置接收消息 URL，验证 GET `echostr` 校验与 POST 消息回调；尝试访问旧路径 `/channels/wecom/wecom/events` | 未配置凭据时自检/发送被禁用或明确拒绝，不伪造成功；配置后自检通过并展示检查明细，测试发送返回真实 `providerMessageId`（群聊不支持模板卡片时自动降级为 Markdown）；GET URL 校验返回解密后的 `echostr` 明文，POST 校验 `msg_signature` 解密后立即 200 ACK 并落库去重；旧无租户路径返回 400 `CHANNEL_CALLBACK_URL_REQUIRED`（无公网入口时可用 `make test` 中企微协议/重试/去重单测验证） |

### 4.6 P5 MCP 与跨系统编排（21 项）

#### MCP 工具注册与调用治理（9 项）

| 编号 | 验收项 | 操作路径 | 预期结果 |
| --- | --- | --- | --- |
| P5-01 | 注册 MCP 服务与凭据掩码 | 进入 `/mcp/servers`，点击「注册服务」，填写服务 Key、名称、Transport（`Streamable HTTP` 或 `HTTP + SSE`）、Endpoint、鉴权方式（Bearer/API Key/OAuth2 Client Credentials/无鉴权）、Secret、出网白名单（必须包含 Endpoint host），提交；本地联调可用 `make mock-mcp` 启动的 `http://127.0.0.1:19090/mcp`、Secret `mock-token`、白名单 `127.0.0.1` | 创建成功并返回 `secretMasked`（如 `****oken`），响应与列表均不出现明文 Secret；凭据加密落库；创建写审计 |
| P5-02 | MCP 服务体检与工具发现 | 在服务行点击体检/测试（`POST /api/v1/mcp-servers/{id}:test`）；点击发现（`:discover`）；打开工具目录 `GET /api/v1/mcp-tools?serverId=...`；刷新/重新发现 | 体检执行真实 `initialize` 与 `tools/list` 并返回健康结果；发现后工具目录缓存工具（Mock 为 4 个：`echo`、`create_ticket`、`delete_customer`、`fail_once`），全名格式 `mcp.{serverKey}.{toolName}`，包含 `inputSchema`；可维护工具风险等级与默认策略 |
| P5-03 | 发布服务与跨租户隔离 | 对已发现工具的服务点击发布（`:publish`）；用 `admin@other.local` 读取该服务详情或工具列表 | 发布后服务可用于 Agent/流程绑定；跨租户读取服务返回 404，工具目录不可见 |
| P5-04 | Agent 真实调用 MCP 与日志脱敏 | 在 `/agents` 创建声明 MCP 工具的 Agent（工具引用如 `mcp:mockmcp.echo`）；在 `/runs` 发起运行并带工具调用参数（如 `{"message":"联系 13800138000 或 test@example.com"}`）；打开运行详情与 `/mcp/invocations` | Agent 运行时通过内部绑定接口解析策略并真实调用 MCP `tools/call`，Run 成功；调用日志落库，参数/结果中的手机号、邮箱已脱敏，展示参数摘要与结果预览，不泄露明文凭据 |
| P5-05 | 高风险工具审批与四眼恢复 | 将 `create_ticket` 风险设为 `high`（默认策略 `approval`），用 `admin@demo.local` 发起包含 `mcp.{serverKey}.create_ticket` 的 Run；打开 `/mcp/approvals`；先由发起人尝试审批；再由 `agent2@demo.local` 通过；最后由 `agent3@demo.local` 通过 | Run 进入 `waiting_approval`；审批队列出现该记录（工具调用审批）；发起人自批返回 403；第一位审批人通过后状态仍为 `pending`，第二位不同审批人通过后为 `approved`；Run 恢复并真实执行 `create_ticket` 后成功 |
| P5-06 | 策略 allow / deny 与出网白名单 | 在 `/mcp/servers` 选中服务，在「调用策略」新增策略：对某工具设为 `deny`，或对租户设为 `allow`/`approval`；尝试注册 endpoint host 不在白名单内的服务（如白名单填 `example.com` 但 Endpoint 为 `http://127.0.0.1:19090/mcp`）；发起对应工具调用 | `deny` 策略在请求上游前拒绝，调用日志记录 `denied` 且不产生上游调用；`allow`/`approval` 按优先级生效，显式 allow 不能绕过 high/critical 风险底线；白名单不匹配时服务创建/调用被拒绝并给出明确错误 |
| P5-07 | 幂等工具 503 自动重试 | 对 `fail_once` 工具配置租户策略 `allow`（风险 `medium` 或 `low`），发起一次工具调用（`POST /api/v1/runs` 带 `toolCalls: [{"toolRef":"mcp.{serverKey}.fail_once","arguments":{}}]`）；查看运行详情与调用日志 | 第一次上游返回 503，运行时仅对幂等/只读工具自动重试（最多 2 次），第二次成功；调用记录 `retryCount=1` 且 Run 成功；非幂等工具不自动重试 |
| P5-08 | HTTP+SSE 连接器真实发现与调用 | 注册 Transport 为 `HTTP + SSE` 的服务，Endpoint 填 `http://127.0.0.1:19090/sse`、Secret `mock-token`、白名单 `127.0.0.1`；发现工具并创建引用其工具的 Agent 发起运行 | 通过旧版 HTTP+SSE 连接器真实完成 `initialize`/`tools/list` 与 `tools/call`；工具目录与调用日志可见；不伪造发现结果 |
| P5-09 | MCP 治理审计 | 管理员进入 `/settings/audit`，分别筛选 `tool.call.started`、`tool.call.completed`、`tool.call.denied`、`tool.call.failed`、`approval.decision` 等动作 | 工具调用与审批决策均写入审计，含资源、结果与耗时/状态摘要；审计不记录明文凭据或未脱敏敏感参数 |

#### 跨系统编排（12 项）

| 编号 | 验收项 | 操作路径 | 预期结果 |
| --- | --- | --- | --- |
| P5-10 | 创建流程草稿与表单式编排 | 进入 `/workflows`，点击「新建流程」，填写流程 Key（小写字母开头、仅小写字母/数字/连字符、至少 2 位）、名称、描述、变更说明，点击「创建草稿」；在编排器中维护基本信息、触发器（手动/Webhook/定时/渠道事件）、流程变量 JSON，以及步骤（MCP 工具调用/Agent 运行/团队运行/人工审批/条件分支/等待），调整顺序后点击「保存草稿」 | 创建后进入编排器，初始草稿为 v1；触发器与步骤表单可编辑并保存成功；Webhook 触发器显示 `X-Forge-Timestamp` 与 `X-Forge-Signature` 说明及回调 URL；变量与参数 JSON 非法时前端明确报错且不保存 |
| P5-11 | 校验、发布不可变与新草稿版本 | 在编排器点击「保存并校验」，查看校验结果；点击「发布当前版本」；尝试修改已发布版本并保存；点击「新建草稿版本」或「基于已发布版本创建新草稿」并修改发布 v2 | 校验返回 `valid=true` 或列出 error/warning 路径；发布后版本状态为 `published`、旧 published 变为 `deprecated`；已发布版本不可修改（界面只读，直接 `PUT` 返回 409）；可基于已发布版本创建新草稿并发布 v2 |
| P5-12 | 手动触发与触发幂等 | 在流程编排器或 `/workflows/runs` 点击「手动触发」，选择已发布流程，填写触发输入 JSON（如 `{"message":"hello-wf"}`）与幂等键，点击「入队执行」；使用相同幂等键再次触发 | 首次返回 202 且 `created=true`，进入 `/workflows/runs/{id}`；相同幂等键再次触发返回 200、同一 Run 且 `created=false`，不重复创建运行 |
| P5-13 | 多步骤真实执行（MCP→条件→Agent→等待→MCP） | 发布包含以下步骤的流程并手动触发：`s1` MCP 工具回显（`{{input.message}}`）→ `s2` 条件分支（如 `{{steps.s1.data.echo}} == "hello-wf"`，then=`s3`，else=`s6`）→ `s3` Agent 运行（目标引用已发布 Agent，goal 含模板变量）→ `s4` 等待 1 秒 → `s5` MCP 工具（`done-{{variables.suffix}}`），以及未选中的 `s6` 分支步骤；在运行详情查看轨迹 | Run 最终 `succeeded`；Turn/Step 轨迹包含 `s1`、`s2`、`s3`、`s4`、`s5` 且 **不包含未选中的 `s6`**；`s3` 产出真实 `childRunId`（子运行可查）；输出包含 `done-ok` 与 `hello-wf`；检查点与事件完整 |
| P5-14 | 人工审批节点暂停与统一审批队列 | 创建并发布包含人工审批步骤的流程（如 `s1` 前置回显 → `s2` 人工审批，`requiredApprovals=1`、`approverRoles=["approver"]` → `s3` 高风险 MCP 工具 → `s4` 回显），由管理员手动触发；打开运行详情与 `/mcp/approvals`；由审批角色（`agent2@demo.local`）通过审批 | 运行进入 `waiting_approval`，详情提示「流程正在等待人工审批」并可点击「前往审批队列」；审批队列出现 `targetType=workflow` 的工作流审批；发起人不能自批；审批通过后流程恢复并继续执行后续步骤直至 `succeeded`；审批被拒绝或超时会使流程失败并记录 `APPROVAL_REJECTED` / `APPROVAL_EXPIRED`，不伪造成功 |
| P5-15 | 工作流内高风险工具调用强制审批 | 在上述审批流程（或单独流程）中配置 `mcp.{serverKey}.create_ticket` 步骤；触发后等待进入 `waiting_approval`；在 `/mcp/approvals` 分别由 `agent2@demo.local` 与 `agent3@demo.local` 两位不同审批人通过；查看运行轨迹 | 即使流程已人工审批，高风险工具仍被策略强制进入 `waiting_approval`；审批队列展示工具调用审批；第一位通过后仍 `pending`，第二位通过后 `approved`；流程恢复并真实执行工具，轨迹与输出包含 `T-` 工单号及预期回显 |
| P5-16 | 步骤失败重试 | 创建流程步骤调用 `fail_once`（幂等工具，租户策略 allow，步骤配置 `retries >= 1`）；每次重试前重置 Mock MCP 计数（`curl -X POST http://127.0.0.1:19090/reset -H "Authorization: Bearer mock-token"`）；触发运行并查看 Step 轨迹 | 第一次调用 503 失败后按 `retries` 重试，第二次成功；Run 最终 `succeeded`，Step 尝试次数/耗时与事件记录重试过程 |
| P5-17 | 断点续跑（检查点） | 创建流程：`s1` 回显成功 → `s2` 调用 `fail_once`（`retries=0`、`onError=fail`）；触发运行，首次调用返回 503 使 Run 进入 `failed`，确认检查点已记录 `s1`；保持 Mock MCP 计数不重置，在运行详情点击「从检查点续跑」 | 续跑后 Run 从 `s1` 之后恢复，`s1` 不重复执行（Turn/Step 轨迹中 `s1` 保持原成功记录），仅重跑失败步骤 `s2`（第 2 次调用 `fail_once` 成功）；最终 `succeeded`；尝试次数 `attempt` 递增且不超过 `maxAttempts`（默认 5） |
| P5-18 | 失败补偿 | 创建流程：`s1` 含 `compensation`（如调用 `echo`，参数 `rollback-{{input.message}}`）且成功 → `s2` 调用被租户策略 `deny` 的工具（如 `delete_customer`，`onError=fail`）→ `s3` 回显；触发运行并查看详情 | Run 最终 `failed`；`s3` 不执行；引擎按已完成节点逆序执行补偿，轨迹出现 `type=compensation` 的 Step 且参数为 `rollback-...`；事件包含 `workflow.compensation.started/succeeded/failed`；输出记录 `compensations`；若补偿工具为高风险仍会进入审批；`onError=continue` 时记录失败后继续执行后续步骤 |
| P5-19 | Webhook 密钥掩码、签名校验与幂等 | 在流程触发器添加 `webhook`（Key 如 `hook`，配置至少 16 位签名密钥），保存并发布；确认版本详情/编排器只展示 `secretMasked` 且 spec 中无明文 `secret`；用脚本按 `X-Forge-Signature: sha256=HMAC-SHA256(secret, timestamp + "." + rawBody)` 计算签名，向 `POST /api/v1/webhooks/tenants/demo/workflows/{workflowKey}/triggers/hook` 发送合法请求；用相同 `X-Forge-Idempotency-Key`（或 `X-Forge-Delivery-Id`）重发；再发送错误签名与过期时间戳（`X-Forge-Timestamp` 超出 300 秒窗口） | 密钥只返回掩码、不泄露明文；合法签名首次返回 202 且 `created=true`，重复投递返回 200、同一 `runId` 且 `duplicate=true`；错误签名返回 401；过期时间戳返回 401；合法触发的流程真实执行成功并包含 payload 数据；审计包含 `workflow.webhook.received` |
| P5-20 | 渠道事件触发与定时领取 | 创建并发布带 `channel` 触发器（`channel=any`、`eventType=ticket.created`）与 `schedule` 触发器（如 daily 09:00 Asia/Shanghai）的流程；确认发布响应/版本中定时触发器 `nextRunAt` 非空；调用内部接口 `POST http://127.0.0.1:8082/internal/v1/workflows/channel-events`（带 `X-Forge-Internal-Token: local-internal-token`、`X-Forge-Tenant` 与事件体 `eventId`/`channel`/`eventType`/`payload`），重复投递同一 `eventId`；调用 `POST http://127.0.0.1:8082/internal/v1/workflows/schedules:run-due`（带内部令牌与租户头）；也可在控制台通过工单创建验证 `ticket.created` 触发 | 发布时计算并返回定时触发器 `nextRunAt`；首次事件匹配已发布流程并创建 Run，重复 `eventId` 返回同一 Run（幂等，重复响应 `created=false`）；定时领取接口返回 `created` 计数，按 `schedule:<triggerKey>:<epoch>` 幂等建 Run，默认仅轮询配置的租户；事件/定时触发均真实执行 |
| P5-21 | 跨租户隔离与编排审计 | 用 `admin@other.local` 访问 demo 流程详情、流程运行详情、手动触发 demo 流程、调用 `POST /api/v1/webhooks/tenants/other/workflows/{demoWorkflowKey}/triggers/hook`；管理员在 `/settings/audit` 筛选 `workflow.version.publish`、`workflow.webhook.received`、`workflow.run.succeeded`、`workflow.run.failed` | 跨租户读取流程/运行返回 404，跨租户手动触发返回 404，跨租户 Webhook 路径找不到流程返回 404；编排发布、Webhook 接收、运行成功/失败均写入审计；所有数据访问仍受 RLS 约束 |

---

## 5. 常见故障排查

| 现象 | 可能原因 | 排查与处理 |
| --- | --- | --- |
| `make build` 报 Java 版本或编译失败 | 未使用 JDK 21 | `java -version` 确认 21；设置 `JAVA_HOME` 指向 JDK 21 后再执行 `make build` |
| 提示找不到 `mvn` | 本机没有全局 Maven | 使用仓库自带 wrapper：`make MVN=./mvnw build`（其他 make 目标同理） |
| 依赖启动失败或 `wait-deps.sh` 超时 | Docker 未启动、端口 5432/6379/9000 被占用、镜像拉取失败 | 查看 `docker compose -f deploy/compose/docker-compose.yml ps` 与容器日志；释放占用端口或修改 compose 映射后重试 `make deps` |
| `make migrate` 提示找不到 jar | 未先构建 | `make migrate` 已依赖 `make build`；直接运行 `./tools/migrate.sh` 前先执行 `make build` |
| 服务启动失败或健康检查 90 秒超时 | 数据库未就绪、端口冲突、配置缺失 | 查看 `.run/forge-api.log`、`.run/forge-runtime.log`、`.run/forge-model-gateway.log`、`.run/forge-channel-gateway.log` 的异常栈；确认 8081–8084 未被占用；本地使用 `--spring.profiles.active=local` |
| 本地登录返回 401 | 租户码不是 `demo`/`other`、密码错误、未加载 local profile/种子、账号属于另一租户 | 确认以 `--spring.profiles.active=local` 启动并执行过 `make migrate`；使用第 3 节账号；`admin@other.local` 只能在租户 `other` 登录 |
| 写接口返回 403 `CSRF` | 手工 curl 缺少 `X-CSRF-Token` 或值与 `forge_csrf` Cookie 不一致 | 从登录 Cookie jar 读取 `forge_csrf` 并同时发送 `X-CSRF-Token`；浏览器控制台会自动处理；`/api/v1/webhooks/**` 不使用会话/CSRF |
| 控制台接口 401 或应用访问地址 401 | 浏览器使用的主机名与 Cookie/应用访问 URL 不一致（`localhost` vs `127.0.0.1`） | 统一使用 `http://localhost:5173` 与返回的 `http://localhost:8081/apps/...`；或统一改为 `127.0.0.1` 并相应设置 `FORGE_APP_PUBLIC_BASE_URL` |
| 内部接口返回 401/400 | 缺少 `X-Forge-Internal-Token`、令牌不一致或缺少 `X-Forge-Tenant` | 使用 `FORGE_INTERNAL_TOKEN`（本地默认 `local-internal-token`）并显式传合法租户 UUID |
| 问答没有命中引用或总是兜底 | 文档未 `ready`、知识库可见范围不匹配、问题与文档无关、相似度低于阈值 | 在 `/knowledge` 检查文档状态与分块；换与文档直接相关的问题；查看 `.run/forge-runtime.log` 与网关状态；`FORGE_KNOWLEDGE_MIN_SCORE` 默认 `0.12` |
| 页面显示 Mock 模型 | 未配置 `OPENAI_API_KEY` | 属预期行为；需要真实模型时配置 `OPENAI_API_KEY`（及可选 `OPENAI_BASE_URL`、`OPENAI_CHAT_MODEL`、`OPENAI_EMBEDDING_MODEL`）并重启模型网关；Mock 结果不会被标注为真实 |
| 工单页面看不到数据或操作被拒 | 当前账号为 `member`，或不是工单提交人/处理人 | 使用 `employee@demo.local` 仅能看本人提交的工单；指派/流转/内部备注使用 `agent@demo.local` 或管理员账号 |
| 飞书/企微保存配置按钮不可用或报缺少加密密钥 | `FORGE_CHANNEL_ENCRYPTION_KEY` 未配置或渠道网关未启动 | 本地默认使用开发密钥；确认 8084 服务健康；生产必须显式配置加密密钥并保证多实例一致 |
| 飞书/企微自检或测试发送失败 | 凭据无效、未配置真实应用、回调地址不可公网访问、接收人 ID 不存在 | 检查 `.run/forge-channel-gateway.log`；确认后台应用权限与接收人 `open_id`/`chat_id`/`userid`；本地无公网入口时回调需通过内网穿透或仅用单测验证协议 |
| 定时报表立即执行失败 | 接收人未绑定飞书身份、飞书渠道未配置、未传接收人/群 | 执行记录会显示真实错误原因；先配置飞书渠道并绑定身份，或调整接收人/群 ID；失败不会伪造成功 |
| P3 部署失败或健康检查超时 | 缺少 `python3`、端口 18100–18199 耗尽、旧静态进程占用、访问策略/产物异常 | 确认 `python3 --version`；查看 `.run/forge-api.log` 与部署记录 `failureReason`；`make down` 会按 `.run/apps` 清理本地应用进程；本地健康检查最长约 10 秒 |
| P3 应用页面 401/403 | 未登录、可见范围/角色不匹配、匿名访问未放开 | 确认已登录且角色命中 `access-check`；`/apps/**` 当前统一要求登录会话；匿名访问策略暂未放开 |
| P5 MCP 注册/调用失败 | Mock MCP 未启动、Secret 与 `mock-token` 不一致、Endpoint host 不在白名单、本地出网开关未开、工具未发现/发布 | 执行 `curl -s http://127.0.0.1:19090/health`；确认白名单含 `127.0.0.1`、鉴权方式与 Secret 正确、已 `:discover` 并 `:publish`；本地允许回环地址（`forge.mcp.allow-local-endpoints=true`） |
| 高风险工具调用一直卡在待审批 | 审批人角色不匹配、发起人尝试自批、高风险需要 2 名不同审批人、审批超时 | 用 `agent2@demo.local` 与 `agent3@demo.local` 分别审批；查看 `/mcp/approvals` 展开的审批人范围与已通过记录；超时会自动过期并把结论返回运行 |
| 流程发布失败 | spec 校验错误：步骤 ID 重复/为空、图有环、缺少必填字段、Webhook 密钥不足 16 位、未配置步骤或引用无效 | 查看编排器校验结果中的 `path` 与 `message` 逐项修正；Webhook 密钥需 ≥16 位；草稿可重复保存校验 |
| 流程运行停在 `waiting_approval` | 人工审批未处理或工作流内高风险工具待四眼审批 | 运行详情点击「前往审批队列」；使用具备 `approver` 角色的账号；发起人不能自批；高风险默认 2 人 |
| 流程 Webhook 返回 401/404 | 签名错误、时间戳缺失或超出 300 秒窗口、租户/流程/触发器不存在、流程未发布、密钥未配置 | 按 `X-Forge-Signature: sha256=HMAC-SHA256(secret, timestamp + "." + rawBody)` 重算；检查 `X-Forge-Timestamp` 为秒级时间戳；确认流程已发布且路径为 `/api/v1/webhooks/tenants/{tenantCode}/workflows/{workflowKey}/triggers/{triggerKey}` |
| 流程续跑报状态冲突或次数耗尽 | 当前状态不允许 resume、`attempt` 已达 `maxAttempts`（默认 5） | 仅 `failed/canceled/expired` 可续跑；调整 `FORGE_WORKFLOW_MAX_ATTEMPTS` 或重新触发；查看运行详情错误码 `WORKFLOW_STATE_CONFLICT` |
| 定时流程/报表未自动执行 | 当前租户不在调度租户列表，或未到 `nextRunAt` | 默认仅轮询 demo 租户 UUID；多租户设置 `FORGE_WORKFLOW_SCHEDULER_TENANTS` / `FORGE_REPORT_SCHEDULER_TENANTS`；也可手工调用内部 `run-due` 接口验证领取 |
| `make verify` 个别项失败 | 服务未全部启动、Mock MCP 19090 被占用、前置验证残留数据或端口冲突 | 确认 2.4 节健康检查全部通过；释放 19090 或 `make mock-mcp` 手动启动；查看 `.run/*.log` 对应 traceId；重跑前可 `make down && make up`（需要彻底清理时使用 2.6 节 `down -v`） |
| 审计日志查不到某操作 | 使用了错误筛选动作名、审计异步失败或写操作未经过审计切面 | 清空筛选按时间范围查找；查看服务日志中的审计写入错误；运行时审计为异步尽力写入，失败会告警但不影响业务 |
| 日期/分区相关写入失败 | `rt.run_event` 等按月分区只预建到固定月份 | 检查数据库当前日期与分区范围；必要时按迁移脚本方式补充分区后再验收 |

---

## 6. 已知限制

以下限制与当前代码一致，验收时请按实际行为判断，不要求未实现能力“通过”：

### 6.1 平台与安全

- 本地密码登录、`forge.auth.mode=dev` 仅允许 `forge.env=local`；非本地环境必须使用 OIDC 并配置 `FORGE_SESSION_SIGNING_KEY`，OIDC 仅单测覆盖，未接真实 IdP。
- 单账号不支持跨租户切换；租户创建/删除未开放 API，仅 seed 的 `demo` / `other`。
- 登出吊销在 `forge-api` 即时生效，`forge-runtime` / `forge-channel-gateway` 仍按 JWT 过期时间失效；尚未接 Redis 共享吊销。
- 运行时审计经内部接口异步批量写入，失败仅告警；失败写请求未统一记录审计；OTel 追踪默认关闭。
- 对象存储 MinIO 已随 Compose 启动但服务尚未读写（知识原文暂存 `kb.document.content`）。
- `rt.run_event` 等分区表仅手工预建有限月份，缺少自动分区维护。
- 无任意自定义脚本沙箱、跨实例分布式运行队列、Jib/CI 镜像构建。

### 6.2 P1 知识与工单

- 知识格式仅 txt/md（≤5 MB），同步摄取，不支持 PDF/Word/网页/OCR；摄取失败不自动重试。
- 知识 ACL 仅 `tenant` / `admins` 两级，不支持用户组/部门/文档级 ACL；无混合检索/重排；引用一致性校验未实现。
- 工单 `pending_approval` 状态仅预留，接口不允许进入；AI 摘要/建议回复保留空态未接入；24h 去重、自动分派、SLA 暂停/工作日历/48h 自动确认未实现；7 日重开已实现；控制台未开放手工建单入口（后端支持）。
- 模型网关未写 `gw.usage_record`，无租户配额、限流与成本看板；真实 OpenAI 兼容 Provider 尚未用真实企业密钥联调。
- 飞书/企微渠道需真实应用凭据与公网 HTTPS 回调入口；本地仅能验证未配置安全状态、凭据掩码/审计、自检与测试发送（需真实凭据）以及单测覆盖的协议/验签/去重/重试；本地未自动联调真实飞书/企微开放平台。

### 6.3 P2 报表与定时

- 定时报表仅支持日/周：日报统计昨天、周报统计过去 7 天，不支持自定义 cron/月报等周期。
- RLS 下调度器不能跨租户扫描，只遍历 `FORGE_REPORT_SCHEDULER_TENANTS`（默认仅 demo）；生产需外部调度器按租户调用内部接口。
- 报表查询使用 `page/pageSize`（offset），`pageSize` 上限 200，导出上限 20000 行；不保存完整 CSV 副本，下载时按参数重查。
- 飞书报表推送仅摘要文本 + 控制台链接，不发送 CSV 附件；接收人需已绑定飞书身份；未配置渠道时执行会失败并重试。
- SLA 口径未扣除挂起时长、无工作日历；成本指标未接入。

### 6.4 P3 应用平台

- prod 驱动只生成 K8s 清单（`status=rendered`、`applied=false`），不连接集群、不下发、不计为发布成功；Ingress 默认未开启 TLS 重定向。
- 本地驱动使用 `python3 -m http.server` 托管无脚本静态 HTML，仅绑定 `127.0.0.1`，无 TLS/限流/独立配额；成功部署后旧进程保留用于快速回滚，可能累积本地进程。
- 页面只渲染 chat/form/ticket 入口页；表单提交按钮禁用，不内置模型调用或任意 JS；`/apps/**` 当前统一要求登录会话，匿名访问策略暂未放开。
- 应用触发器仅保存与校验结构，未接入统一 Webhook 接收/定时调度（P5 跨系统编排的 Webhook/定时属于工作流能力，不是 `cp.app_trigger` 接收端）。
- 部署同步执行且无分布式锁，同一应用并发部署最后写入者生效；应用仅支持归档，不物理删除版本/部署产物；K8s 驱动未接集群凭据与自动回滚。

### 6.5 P4 多智能体

- 团队仅支持创建/查询，不支持编辑成员或可视化拖拽画布。
- Supervisor / Pipeline 成员按顺序串行执行，`maxConcurrency` 只做校验与记录，未做并行调度。
- Run 队列、租户并发计数与每日配额为单实例内存实现，多副本需改为 Redis 令牌桶/共享队列。
- 续跑以 Run 创建时冻结的定义为准，不自动采用 Agent 新版本；团队运行时模型无密钥时走 Mock，并在运行详情显式标注，不冒充真实推理。
- 渠道事件与工单通知已接入，但企微/飞书真实外部联调仍需公网入口与企业应用凭据。

### 6.6 P5 MCP 与跨系统编排

- MCP 工具调用入口目前由 Run 的 `toolCalls` 显式驱动，模型侧自动工具选择未接入 OpenAI `tool_calls` 循环。
- 审批等待采用运行线程轮询数据库（工具审批约 1 秒，工作流审批约 500ms）；多副本部署需改事件通知或租约队列。
- 出网校验在应用层做 DNS 解析与地址判断，未接入企业级 egress gateway / NetworkPolicy；本地允许显式声明的 `127.0.0.1/localhost`。
- MCP/工作流凭据主密钥为进程内 AES 数据密钥（local 有开发默认值，非 local 必须显式配置），未接 KMS/Vault 与轮换；SSE 旧版传输按单次会话读取，无断线重连与 session 续期。
- 工作流定义保存在 `cp` schema、执行状态在 `rt` schema；runtime 通过内部接口读取已发布快照，不直接访问 `cp`。
- 工作流定时触发复用租户轮询调度模式（runtime `WorkflowScheduler` 调 api 领取到期触发器，`FOR UPDATE SKIP LOCKED`），默认仅轮询 demo 租户，多租户需配置 `FORGE_WORKFLOW_SCHEDULER_TENANTS`。
- Webhook 密钥必须显式配置（≥16 位），AES-GCM 存密文与掩码，版本 spec 剥离明文；时间窗默认 300 秒；未接 KMS/Secret Manager。
- 工作流人工审批与工作流内工具审批共用 `rt.approval`（新增 `target_type=run|workflow`），统一进入 `/mcp/approvals`；发起人不能自批，高风险默认 2 人四眼；引擎以阻塞轮询等待审批或子运行，占用独立 `workflowExecutor`（core 2 / max 4 / queue 50）。
- 失败补偿仅支持 `mcp_tool`，按已完成节点逆序执行；补偿工具若为高风险仍会进入审批；补偿动作幂等由外部工具自身保证，平台未做补偿去重；`onError=continue` 仅记录失败后继续。
- 人工 resume 次数上限默认 5（`FORGE_WORKFLOW_MAX_ATTEMPTS`）；仅 `failed/canceled/expired` 可续跑。
- 条件分支在平坦步骤列表上实现：未显式 `next` 时按顺序执行；线性推进到未选中分支入口即结束，需要汇合时需显式配置 `next`；未提供可视化分支画布。
- 步骤级 `timeoutSeconds` 当前用于 Agent/Team 等待（默认 300 秒）；审批节点超时由 `expiresInSeconds` 控制；MCP 工具调用超时沿用全局 `FORGE_MCP_REQUEST_TIMEOUT_SECONDS`（默认 30 秒），未做步骤级覆盖。
- 渠道事件当前接入工单创建 `ticket.created`（`channel` 取工单来源），其他渠道事件源待接入；定时触发器仅支持 daily/weekly。
- 流程运行取消在步骤边界或等待点生效，不能强杀正在执行的同步步骤；子运行/工具调用的耗时仍受各自超时限制。

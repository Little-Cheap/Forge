# Forge 平台

多租户 Agent 平台，P0（M0 基础设施）代码骨架。本仓库按照 `docs/architecture/` 与
`docs/product/04-v1-detailed-design.md` 实现：四个服务可编译启动，本地依赖一条命令拉起，
P0 表模型与 RLS 已落地，写操作审计、健康检查与基础配置管理可用。

本轮**包含** `forge-console` React 控制台：问答、工单、知识库、质量看板与租户/审计/功能开关管理页；
其中身份、租户、功能开关、审计与渠道健康走真实接口。仍**不包含**：问答/工单/知识库/看板的业务接口、
应用构建/部署执行（全部返回 501）、完整 Agent 运行时与渠道协议实现，这些页面用明确空状态占位，不伪造数据。

## 1. 模块结构

```
forge-bom/                依赖版本统一管理
forge-common/             租户上下文、错误模型、ULID/UUIDv7、审计注解、RLS 拦截器、Web 过滤器
forge-contracts/          API DTO、审计事件、事件信封
forge-plugins/
  forge-plugin-spi/       模型/检索/工具/渠道/沙箱/执行引擎/应用部署 SPI
forge-api/                控制面（Spring MVC）：租户、功能开关、审计查询、内部审计写入、应用 501
forge-runtime/            数据面（Spring WebFlux）：会话/Run/审批/知识库 501 骨架
forge-model-gateway/      模型网关（Spring WebFlux）：OpenAI 兼容接口 + Mock Provider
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
| `make verify` | 11 项冒烟验证：健康、租户隔离、审计落库、501、Mock 模型 |
| `make console` | 启动前端控制台（首次自动 `npm ci`，Vite 默认 5173） |
| `make console-build` | 前端生产构建（`tsc -b && vite build`） |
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
| `/api/**`、`/actuator/**` | `http://localhost:8081` | forge-api |
| `/channels/**` | `http://localhost:8084` | forge-channel-gateway |

代理目标可用 `VITE_FORGE_API_TARGET` / `VITE_FORGE_CHANNEL_TARGET` 覆盖；若前端独立部署，
可设置 `VITE_FORGE_API_BASE` / `VITE_FORGE_CHANNEL_BASE` 直连后端，并在 forge-api 增加 CORS 白名单。

开发态身份按后端现有 dev 模式携带 `X-Forge-Tenant`、`X-Forge-User`、`X-Forge-Roles`
（另带 `X-Request-Id`）。默认值与本地种子一致，可在页面顶部「开发身份」中切换；也可通过
`forge-console/.env.local` 的 `VITE_FORGE_TENANT_ID` / `VITE_FORGE_USER_ID` / `VITE_FORGE_ROLES`
覆盖，示例见 `forge-console/.env.example`。

已接真实接口：`GET /api/v1/me`、`GET/PATCH /api/v1/tenants/{id}`、`GET/PUT/DELETE /api/v1/feature-flags`、
`GET /api/v1/audit-logs`、`GET /channels/health`。问答、工单、知识库与质量看板的业务接口尚未实现，
页面保留原型信息结构并显示明确空状态，不展示伪造的成功数据。

前端质量检查：

```bash
cd forge-console
npm run lint && npm test && npm run build
```

## 4. 端口与入口

| 服务 | 端口 | 健康检查 | 说明 |
| --- | --- | --- | --- |
| forge-api | 8081 | `/actuator/health` | 控制面 CRUD 与审计查询 |
| forge-runtime | 8082 | `/actuator/health` | 会话/Run 等 501 骨架 |
| forge-model-gateway | 8083 | `/actuator/health` | `/v1/models`、`/v1/chat/completions` |
| forge-channel-gateway | 8084 | `/channels/health` | 渠道 Webhook 501 骨架 |
| forge-console | 5173 | Vite 页面 | 控制台开发服务器（`make console`） |
| PostgreSQL | 5432 | `pg_isready` | 数据库 `forge` |
| Redis | 6379 | `PING` | 限流/会话缓存（M1 起使用） |
| MinIO | 9000 / 9001 | `/minio/health/live` | S3 兼容对象存储与控制台 |

所有服务均暴露 `/actuator/health/{liveness,readiness}`、`/actuator/prometheus`、`/actuator/info`。

## 5. 快速体验

本地默认身份是种子租户 `demo`（`018f0000-0000-7000-8000-000000000001`）与管理员
`018f0000-0000-7000-8000-000000000101`，dev 模式下可通过请求头覆盖：
`X-Forge-Tenant`、`X-Forge-User`、`X-Forge-Roles`。

```bash
# 当前身份
curl -s localhost:8081/api/v1/me

# 写入功能开关（会落审计）
curl -s -X PUT localhost:8081/api/v1/feature-flags/app.platform.enabled \
  -H 'Content-Type: application/json' \
  -d '{"enabled":false,"config":{"source":"readme"}}'

# 查询审计
curl -s 'localhost:8081/api/v1/audit-logs?action=feature.flag.update'

# 模型网关（非流式）
curl -s localhost:8083/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -d '{"model":"forge-standard","messages":[{"role":"user","content":"你好"}]}'

# 模型网关（SSE 流式）
curl -N localhost:8083/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -d '{"model":"forge-standard","stream":true,"messages":[{"role":"user","content":"你好"}]}'

# 运行时骨架：501 + RFC 9457
curl -i localhost:8082/api/v1/sessions

# 前端控制台（另开终端，阻塞进程）
make console
# 浏览器打开 http://localhost:5173
```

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

配置项统一以 `forge.*` 开头，启动时校验；`forge.auth.mode=dev` 只允许
`forge.env=local`，否则启动失败。常用环境变量：

| 变量 | 默认值 | 作用 |
| --- | --- | --- |
| `FORGE_ENV` | `local` | 环境标识，控制 dev 认证是否允许 |
| `FORGE_AUTH_MODE` | `dev` | `dev`（请求头模拟）/`jwt`（M1） |
| `FORGE_DB_URL` | `jdbc:postgresql://localhost:5432/forge` | 数据库地址 |
| `FORGE_DB_USER` / `FORGE_DB_PASSWORD` | 按服务区分 | 每个服务使用独立角色 |
| `FORGE_REDIS_HOST` / `FORGE_REDIS_PORT` | `localhost` / `6379` | Redis |
| `FORGE_INTERNAL_TOKEN` | `local-internal-token` | `/internal/**` 服务令牌 |
| `FORGE_MOCK_ENABLED` | `true` | 是否启用 Mock 模型 |
| `FORGE_MOCK_DELAY_MS` | `0` | 流式/非流式模拟延迟 |
| `FORGE_MOCK_ERROR_RATE` | `0.0` | 模拟供应商错误概率 |
| `FORGE_TRACING_ENABLED` | `false` | OTel 链路（M0 默认关闭） |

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
- 审计日志只允许追加：迁移中撤销了应用角色对 `audit.audit_log` 的 UPDATE/DELETE。
- 分区表已创建 2026-12 至 2027-02 的月分区；自动分区维护任务尚未实现（见第 10 节）。

当前迁移统计：6 个 schema、7 个 Flyway 迁移、57 条 RLS 策略。

## 8. 审计设计

- 控制器写方法标注 `@Audited(action, resourceType, resourceIdArg)`，`AuditAspect` 在成功/
  失败后同步写入。
- 每个租户一条哈希链：`chain_head` 行锁 + 自增 `seq`，`hash = SHA-256(prev_hash + 规范化
  JSON)`；可离线校验是否被篡改。
- 审计内容只含动作、资源、结果、IP、UA、requestId、traceId 与耗时摘要，不含正文、
  令牌或密钥。
- 其他服务通过 `POST /internal/v1/audit/events`（`X-Forge-Internal-Token` + `X-Forge-Tenant`）
  批量写入；审计 schema 归 forge-api 所有。
- 审计失败不会回滚业务，但会记录 ERROR 日志与 `forge_audit_write_failures_total` 指标；
  Outbox 重试在 M1 实现。

## 9. 验证结果（本地实测）

- `mvn test`：5 个用例通过（哈希链规范化 2、ArchUnit 3）；Testcontainers 越权用例默认跳过。
- `make verify`：11/11 通过，覆盖四个服务健康检查、`/api/v1/me`、跨租户 404、
  功能开关写入、审计可查、运行时 501、模型网关非流式与 SSE。
- 数据库实测：迁移全部 `success=t`；`forge_api` 在无租户上下文时查询 `cp.tenant` 返回 0 行；
  尝试 `UPDATE audit.audit_log` 返回 `permission denied`。
- 审计链实测：`seq` 连续，`prev_hash` 正确串联，`chain_head.last_hash` 与最后一条一致。

复现：

```bash
make deps && make build && make migrate && make run && make verify
```

集成测试（需要 Docker）：

```bash
mvn -pl forge-api -am -DexcludedGroups= -Dgroups=integration test
```

## 10. 与架构文档的偏差与未完成项

| 项目 | 现状 | 计划 |
| --- | --- | --- |
| IAM / OIDC | M0 未引入 Spring Security，用 `X-Forge-*` 请求头模拟身份，且仅允许 local | M1 接入 OIDC Resource Server + JWT 租户声明 |
| 租户创建 | 只有 seed 的 demo 租户；创建/删除需平台管理员，未开放 API | M1 提供平台管理员接口与双人审批 |
| 应用部署 | 全部 501，仅 `AppRuntimeProvisioner` 空实现 | P1 按 07 文档实现 |
| Agent 运行时 / 渠道 | 仅 501 骨架与 SPI | M3 / M6 |
| 对象存储 | Compose 已拉起 MinIO，服务尚未读写 | M3 产物与知识库接入 |
| 分区维护 | 仅手工创建 3 个月分区 | 增加定时任务或 pg_partman |
| 审计投递 | forge-api 内同步 JDBC 写入；内部批量接口已就绪，其他服务尚未调用 | M1 Outbox + 重试与校验任务 |
| 日志 | 文本日志 + traceId/tenantId MDC | 后续切换 JSON 编码 |
| 追踪 | OTel 依赖已引入但默认关闭 | 接入 OTLP Collector 后开启 |
| 插件模块 | 只创建 `forge-plugin-spi`；`forge-plugin-model/tool/channel` 待首个真实适配器出现时创建 | M2/M5/M6 |
| 镜像 | 未配置 Jib/CI | 部署阶段补充 |
| 文档表结构偏差 | `cp.team_member` 增加 `tenant_id` 以满足 RLS 规则；`cp.app*` 按 07 文档不迁移 | 与架构师确认后回写文档 |

## 11. 下一步（M1 建议）

1. 引入 Spring Security + OIDC，移除 dev 请求头；租户上下文改由 JWT `tid` 注入。
2. 实现租户创建、用户/角色绑定与权限点初始化，补齐控制台所需接口。
3. 审计 Outbox + 定时校验哈希链，补内部审计写入的客户端与重试。
4. 增加 Testcontainers 越权用例到 CI，覆盖连接池复用与跨租户写。
5. 控制台继续接入问答/工单/知识库/看板接口，并补 OpenAPI 契约生成（基于现有 DTO）。

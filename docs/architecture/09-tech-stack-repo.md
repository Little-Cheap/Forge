# 09 技术栈与仓库结构

## 1. 选型原则

1. **跟上游一致**：运行时是 Java/Reactor，平台主体用 Java，避免多语言胶水层。
2. **少组件**：能复用 PostgreSQL/Redis 的不引入新中间件；每个新增组件必须写清不可替代性。
3. **可私有化**：所有组件支持私有云/信创替代路径，不绑定单一云厂商托管服务。
4. **团队可维护**：优先主流框架与成熟运维体系，不用冷门技术换短期效率。
5. **契约优先**：API/事件先定义再实现，前后端并行。

## 2. 技术栈

### 2.1 后端

| 领域 | 选型 | 理由 | 代价 |
| --- | --- | --- | --- |
| 语言 | Java 21（LTS） | agentscope 要求 17+；21 提供虚拟线程、record、sealed | 升级需验证依赖兼容 |
| 框架 | Spring Boot 3.5.x | 生态成熟，Security/Actuator/Validation 开箱即用 | 启动与内存开销高于轻量框架 |
| Web | Spring WebFlux（运行时/网关）+ Spring MVC（控制面） | 运行时天然 Reactor/SSE；控制面 CRUD 用 MVC 更简单 | 两套栈增加认知成本，需明确边界 |
| Agent 内核 | agentscope-core / harness 2.0.x | 复用推理循环、事件、沙箱、编排（D1） | 受上游版本节奏约束 |
| 安全 | Spring Security 6 + OAuth2 Resource Server | JWT、OIDC、方法级鉴权成熟 | 配置复杂，需封装 |
| 持久化 | MyBatis-Plus 3.5 + Flyway | SQL 可控、便于 RLS/分区/复杂查询；迁移可审计 | 无 ORM 级联便利，需手写映射 |
| 连接池 | HikariCP | 默认、稳定 | 需定制 RLS 上下文重置 |
| 校验 | Jakarta Validation + JSON Schema Validator | DTO 与工具参数双校验 | 两套注解需规范 |
| 序列化 | Jackson 2.x | 与 Spring/上游一致 | 多态事件需显式类型注册 |
| 任务队列 | Redis Streams | 已有 Redis，支持消费组/ACK | 无跨区域复制，需自建重试 |
| 定时任务 | 数据库租约 + ShedLock 风格实现 | 避免引入 Quartz 集群 | 精度分钟级，不适合秒级调度 |
| 规则/表达式 | 自研 JSON 策略评估器 | P0 策略简单（D10） | 表达能力有限 |
| 测试 | JUnit 5 + Mockito + Testcontainers + ArchUnit | 集成测试贴近真实依赖；架构规则可执行 | Testcontainers 需要 Docker/CI 资源 |

### 2.2 前端

| 领域 | 选型 | 理由 |
| --- | --- | --- |
| 框架 | React 19 + TypeScript 5（strict） | 生态与人才储备；类型安全 |
| 构建 | Vite 6 | 启动快、配置简单 |
| UI | Ant Design 5 | 企业中后台组件齐全，中文生态好 |
| 数据 | TanStack Query 5 | 缓存、重试、失效策略清晰 |
| 路由 | React Router 7 | 标准方案 |
| 流式 | fetch + ReadableStream（SSE） | 需要自定义 Header/中断，`EventSource` 不够 |
| 图表 | ECharts 5 | 报表场景能力强 |
| 测试 | Vitest + Playwright | 单测 + 端到端 |
| 规范 | ESLint + Prettier + Stylelint | 统一风格 |

### 2.3 数据与基础设施

| 组件 | 选型 | 用途 | 备注 |
| --- | --- | --- | --- |
| 关系库 | PostgreSQL 16 | 元数据、会话、审计、用量、pgvector | 单集群多 schema（D3） |
| 向量 | pgvector 0.7+（HNSW） | 知识库检索 | 超阈值迁移（D4） |
| 缓存/队列 | Redis 7.2（Cluster） | 会话缓存、限流、Streams、锁 | 非真相源 |
| 对象存储 | S3 兼容（MinIO/OSS/COS） | 文件、产物、事件归档 | 私有化用 MinIO |
| 身份 | Keycloak（可选） | SAML/LDAP broker | 已有 IdP 可省 |
| 密钥 | 云 KMS / Vault（P1） | 信封加密、凭据 | P0 云 KMS 即可 |
| 容器 | Kubernetes 1.28+ | 运行时、沙箱、服务编排 | 沙箱需 gVisor |
| 入口 | ingress-nginx + WAF | TLS、路由、限流 | 云 WAF 可选 |
| 镜像仓库 | Harbor / 云 ACR | 镜像与 Helm Chart | 需漏洞扫描 |
| CI | GitHub Actions / GitLab CI | 构建、测试、发布 | 按代码托管平台 |

### 2.4 可观测

| 领域 | 选型 |
| --- | --- |
| 追踪 | OpenTelemetry SDK + Collector + Tempo/Jaeger |
| 指标 | Micrometer + Prometheus + Grafana |
| 日志 | Logback JSON + Loki/ELK |
| 告警 | Alertmanager + 飞书/企微机器人 |
| 前端监控 | Sentry（P1） |
| Agent 追踪 | OTel GenAI 语义约定；agentscope 内置埋点 |

## 3. 版本策略

- 生产禁用 `SNAPSHOT`；所有服务版本由 `forge-bom` 统一管理。
- `agentscope` 固定 `2.0.5`（或当前最新 2.0.x patch），升级走「读 release notes → 契约测试 → 灰度」流程。
- Spring Boot 跟随 3.5.x patch；JDK 固定 21；PostgreSQL/Redis 按大版本锁定，patch 随托管服务升级。
- 每季度评估一次依赖大版本；安全漏洞 Critical 7 天内、High 30 天内修复。
- 前端 lockfile 必须提交；Dependabot/Renovate 每周提 PR，CI 全绿才合并。

## 4. 仓库结构

```text
forge/
├── pom.xml                        # Maven 聚合父 POM
├── .mvn/                          # Maven Wrapper
├── docs/
│   └── architecture/              # 本目录（架构蓝图）
├── forge-bom/                     # 依赖版本统一管理
├── forge-common/                  # 通用工具：错误、ID、租户上下文、JSON、时间
├── forge-contracts/               # API DTO、事件 Schema、OpenAPI、内部契约
├── forge-plugins/
│   ├── forge-plugin-spi/          # ModelProvider/Retrieval/ToolConnector/Channel/Sandbox SPI
│   ├── forge-plugin-model/        # DashScope/OpenAI/vLLM 适配
│   ├── forge-plugin-tool/         # MCP/HTTP/内置工具
│   └── forge-plugin-channel/      # 飞书/企微/微信适配
├── forge-api/                     # 控制面服务（cp/audit）
├── forge-runtime/                 # 数据面服务（rt/kb），api/worker 双 profile
├── forge-model-gateway/           # 模型网关（gw）
├── forge-channel-gateway/         # 渠道网关（ch）
├── forge-console/                 # React 控制台
│   ├── src/
│   └── package.json
├── deploy/
│   ├── helm/                      # 每个服务一个 chart + umbrella
│   ├── compose/                   # 本地依赖
│   └── k8s/                       # NetworkPolicy、RuntimeClass、Quota
├── tests/
│   ├── e2e/                       # Playwright 端到端
│   ├── isolation/                 # 跨租户越权测试套件
│   └── load/                      # k6 压测脚本
├── tools/                         # 代码生成、迁移校验、压测数据
├── Makefile                       # 常用命令入口
└── README.md
```

### 4.1 服务内部包结构

```text
forge-api/src/main/java/com/forge/api/
├── config/            # Security、Web、MyBatis、Jackson、OTel
├── auth/              # OIDC/SAML、令牌、会话
├── tenant/            # 租户与配额
├── iam/               # 用户、角色、策略评估
├── agent/             # Agent/Team 注册与发布
├── mcp/               # MCP 注册、工具策略、凭据租约
├── channel/           # 渠道账号配置
├── app/               # 应用扩展位（SPI + 501 接口）
├── audit/             # 审计写入、哈希链、查询
├── internal/          # 内部 API
└── web/               # Controller、DTO 装配、异常处理
```

```text
forge-runtime/src/main/java/com/forge/runtime/
├── config/
├── session/           # 会话生命周期、历史消息
├── run/               # 状态机、调度、租约、检查点
├── agent/             # AgentDefinitionCompiler、执行引擎适配
├── orchestrator/      # Supervisor/Pipeline
├── tool/              # 工具执行、策略、审批、脱敏
├── memory/            # 摘要、长期记忆
├── knowledge/         # 摄取、检索、ACL
├── approval/
├── event/             # 事件持久化、Redis 分发、SSE
├── sandbox/           # K8s 沙箱生命周期
└── internal/
```

### 4.2 模块依赖规则

```text
forge-common ← forge-contracts ← forge-plugins/spi
        ↑              ↑
   forge-api    forge-runtime    forge-model-gateway    forge-channel-gateway
        └──────────────┴───────────────┴──────────────────────┘
                    只允许依赖 common/contracts/spi
```

- 服务之间**不互相依赖实现模块**，只共享 `forge-contracts`。
- `forge-runtime` 不得依赖 `forge-api`；`forge-api` 不得依赖 `forge-runtime`。
- 插件只依赖 SPI 与 common，不得依赖具体服务。
- ArchUnit 固化以上规则，CI 失败即阻断合并。

## 5. 编码规范

- 格式化：Spotless + google-java-format（Java），Prettier（TS/CSS/Markdown）。
- 命名：类 `UpperCamel`，方法/变量 `lowerCamel`，常量 `UPPER_SNAKE`，包全小写。
- DTO：入参/出参用 record；实体不直接暴露给 Controller；MapStruct 或手写转换。
- 异常：业务异常继承 `ForgeException`，带稳定 `code`；全局 `@RestControllerAdvice` 转 RFC 9457。
- 日志：结构化 JSON，字段 `traceId/tenantId/userId/runId/code`；禁止打印令牌、密码、完整提示词。
- 空值：使用 `Optional` 仅限返回值；禁止 `null` 作为集合返回值。
- Lombok：仅允许 `@Getter/@RequiredArgsConstructor/@Builder`；实体禁止 `@Data`。
- SQL：MyBatis XML 参数化；禁止字符串拼接；分页必须带 `tenant_id`。
- 注释：解释「为什么」，不写「是什么」；公共 API 用 Javadoc 说明副作用与幂等性。
- 提交：Conventional Commits（`feat:`/`fix:`/`docs:`/`refactor:`），PR 必须关联 ADR 或 Issue。

## 6. 配置与环境

| 环境 | 用途 | 数据 | 模型 |
| --- | --- | --- | --- |
| `local` | 开发 | Docker Compose PostgreSQL/Redis/MinIO | Mock 网关 + 可选真实 Key |
| `dev` | 联调 | 共享集群，独立 namespace | 测试 Key，低配额 |
| `staging` | 预发 | 与生产同构，脱敏数据 | 与生产同路由，低配额 |
| `prod` | 生产 | 生产数据 | 正式配额 |

- 配置优先级：环境变量 > `application-{profile}.yaml` > `application.yaml`；密钥只来自 K8s Secret/环境变量。
- 所有配置项带默认值与校验（`@ConfigurationProperties` + `@Validated`），启动时失败优于运行时报错。
- 功能开关存 `cp.feature_flag`，支持按租户灰度；启动开关（如 `app.platform.enabled`）走环境变量。
- 禁止在镜像中打包环境配置；同一镜像跨环境部署。

## 7. CI/CD

```mermaid
flowchart LR
    A["Push / PR"] --> B["Lint + Format"]
    B --> C["Unit Test"]
    C --> D["Integration Test<br/>Testcontainers"]
    D --> E["ArchUnit + 契约检查"]
    E --> F["镜像构建 Jib<br/>SBOM + 扫描"]
    F --> G["部署 dev"]
    G --> H["E2E + 隔离测试"]
    H --> I["人工审批"]
    I --> J["部署 staging"]
    J --> K["压测/冒烟"]
    K --> L["生产灰度"]
    L --> M["全量 + 观察"]
```

- 分支：trunk-based，短分支、频繁合并；合并需 1 名 reviewer + CI 全绿。
- 数据库迁移作为独立 Job，部署前执行，带分布式锁；迁移必须向后兼容（expand/contract）。
- 发布：Helm revision + 镜像 digest 固定；支持 `helm rollback` 与按服务独立发布。
- 回滚：应用回滚不依赖数据库回滚；破坏性迁移延后一个版本。
- 产物：镜像、Helm Chart、SBOM、测试报告、OpenAPI diff 全部归档。

## 8. 测试策略

| 层 | 范围 | 工具 | 门禁 |
| --- | --- | --- | --- |
| 单元 | 领域逻辑、策略评估、状态机 | JUnit 5 + Mockito | 行覆盖 ≥ 60%，核心模块 ≥ 80% |
| 集成 | DB/Redis/MCP/对象存储 | Testcontainers | 必须通过 |
| 契约 | OpenAPI 兼容、事件 schema | openapi-diff + JSON Schema | 破坏性变更阻断 |
| 架构 | 模块依赖、命名 | ArchUnit | 必须通过 |
| 隔离 | 跨租户访问矩阵 | 自研测试套件 | 每次发布必跑 |
| E2E | 关键用户旅程 | Playwright | 冒烟全绿 |
| 压测 | 会话/流式/队列 | k6 + 自定义指标 | 达标才可上线 |
| 评测 | RAG/Agent 质量 | 黄金集 + LLM 评审 | 不低于基线 |

**必须固定的回归用例**：

- 租户 A 访问租户 B 的 session/run/agent/document → 404。
- 无租户上下文执行 SQL → 失败关闭。
- SSE 断线重连从 `seq` 续传，不重复不丢。
- 审批并发点击只产生一次决策。
- 工具超时/失败不导致 Run 卡死。
- 运行时被杀后 30s 内恢复。

## 9. 部署

```text
deploy/helm/
├── forge-api/
├── forge-runtime/
├── forge-model-gateway/
├── forge-channel-gateway/
├── forge-console/
├── forge-sandbox/          # RuntimeClass、NetworkPolicy、Quota、镜像白名单
└── forge-umbrella/         # 组合部署与依赖顺序
```

每个 chart 包含：

- `Deployment`（readiness/liveness/startup probe）、`Service`、`HPA`、`PDB`。
- `ServiceAccount`、`Role/RoleBinding`（最小权限）、`NetworkPolicy`。
- `ConfigMap`（非敏感配置）、`Secret` 引用（External Secrets P1）。
- 资源 requests/limits；JVM 参数 `-XX:MaxRAMPercentage=75`。
- 迁移 Job（`helm.sh/hook: pre-install,pre-upgrade`）。

环境差异只通过 `values-{env}.yaml` 注入，不维护多套模板。

## 10. 可观测与告警

| 信号 | 关键指标 | 告警阈值 |
| --- | --- | --- |
| 可用性 | 各服务 5xx 比例 | > 1%（5 分钟） |
| 延迟 | 首 token p95、API p95 | > 2.5s / > 500ms |
| 队列 | 待处理 Run 数、等待时长 | > 1,000 / p95 > 30s |
| 模型 | 供应商错误率、TTFT、配额拒绝 | > 2% / > 5s / 突增 |
| 工具 | 错误率、审批积压 | > 5% / > 20 |
| 沙箱 | 创建失败、超时、孤儿 Pod | > 1% / > 0 |
| 数据 | 复制延迟、连接池耗尽、慢查询 | > 10s / > 90% / > 1s |
| 成本 | 单租户日成本环比 | > 50% |

- Trace 采样：默认 10%，错误与慢请求 100%；日志与 trace 通过 `traceId` 关联。
- 每个租户可在控制台看到自己的用量、成本、错误率；平台侧看聚合与 Top N。
- Runbook 覆盖：模型供应商故障、Redis 故障、PG 主从切换、队列积压、沙箱泄漏、渠道 token 失效。

## 11. 安全基线

- 镜像：非 root、只读根文件系统、drop capabilities、固定 digest、每日扫描。
- K8s：PodSecurity `restricted`；NetworkPolicy 默认拒绝；Secret 不挂载到沙箱。
- 依赖：`mvn dependency-check`/Trivy + 前端 `pnpm audit`；Critical 阻断发布。
- 密钥：gitleaks 扫描；仓库禁止任何真实密钥；示例用 `secret:xxx` 引用。
- API：统一鉴权、输入校验、限流、CORS 白名单、CSRF（Cookie 模式）、安全响应头。
- 数据：备份加密、恢复演练每季度；导出需审批与水印。

## 12. 本地开发

```bash
make deps        # docker compose up -d postgres redis minio
make migrate     # 执行 cp/rt/kb/ch/gw/audit 迁移
make api         # 启动 forge-api（local profile）
make runtime     # 启动 forge-runtime-api + worker
make gateway     # 启动 model-gateway（mock provider 可选）
make channel     # 启动 channel-gateway
make console     # pnpm dev
make test        # 单元 + 集成
```

本地默认租户 `demo`、管理员 `admin@demo.local`、Mock 模型（固定回复 + 可控延迟/错误），便于离线开发与前端联调。

## 13. 待确认

- 代码托管平台（GitHub/GitLab/自建）决定 CI 实现。
- 是否已有 Kubernetes 与镜像仓库；是否允许公网拉取 Maven/npm 依赖（影响私有代理）。
- 信创环境要求（国产 CPU/OS/数据库）会改变 JDK、PostgreSQL、Redis 选型。
- 是否需要多语言 SDK（Java 之外）对外提供 OpenAPI SDK。

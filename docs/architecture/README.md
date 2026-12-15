# Forge 技术架构蓝图（P0）

> 状态：Draft v0.1 · 2026-12-15 · 负责人：架构师
> 适用范围：P0 阶段——企业知识问答、智能客服、报表生成、通用助手，接入飞书/微信渠道
> 上游依赖：[agentscope-java](https://github.com/agentscope-ai/agentscope-java) 2.0.x（Apache-2.0，JDK 17+）

## 1. 一句话架构

Forge 是**控制面与数据面分离**的多租户 Agent 平台：Agent 推理循环、事件模型、会话/记忆、沙箱、多智能体编排、MCP 客户端与 IM 连接器**复用 agentscope-java**；租户与权限、模型网关、MCP 治理、渠道统一会话、应用构建与部署、审计计费**由 Forge 自研**。

P0 部署形态：4 个服务（`forge-api`、`forge-runtime`、`forge-model-gateway`、`forge-channel-gateway`，其中 runtime 以 api/worker 两种形态部署）+ 1 个 React 控制台 + 按需创建的 K8s 沙箱 Pod。控制面与运行时通过内部 API 和领域事件解耦，运行时不直接读写控制面 schema。

## 2. 文档地图

| 文档 | 内容 | 主要读者 |
| --- | --- | --- |
| [00-architecture-decisions.md](./00-architecture-decisions.md) | 12 条关键决策（ADR）：选型、理由、代价、变更触发条件 | 全员 |
| [01-system-architecture.md](./01-system-architecture.md) | 分层、部署视图、服务边界、数据所有权、复用/自研切分、关键链路、NFR | 全员 |
| [02-tenancy-iam-audit.md](./02-tenancy-iam-audit.md) | 租户隔离、RLS、RBAC/ABAC、SSO、服务间认证、审计日志 | 后端、安全 |
| [03-agent-runtime.md](./03-agent-runtime.md) | 会话与 Run、多智能体编排、记忆、工具调用、长任务断点续跑、沙箱与配额 | 后端、运行时 |
| [04-model-gateway.md](./04-model-gateway.md) | 多模型路由、租户配额、成本计量、私有模型、BYOK、OpenAI 兼容接口 | 后端、SRE |
| [05-mcp-tool-registry.md](./05-mcp-tool-registry.md) | 连接器规范、注册发布、权限与审批、凭据管理、出网与审计 | 后端、安全 |
| [06-channel-adapters.md](./06-channel-adapters.md) | 网页/飞书/微信统一消息、身份映射、会话映射、回调与限流 | 后端 |
| [07-app-platform.md](./07-app-platform.md) | 应用模型、部署单元、发布回滚、P0 扩展位与 SPI（不实现） | 后端、产品 |
| [08-data-model-api.md](./08-data-model-api.md) | Schema/表/索引、Redis 与对象存储、事件协议、REST/SSE 契约 | 后端、前端 |
| [09-tech-stack-repo.md](./09-tech-stack-repo.md) | 技术栈与理由、版本策略、仓库结构、规范、CI/CD、测试与可观测 | 全员 |
| [10-p0-roadmap-risks.md](./10-p0-roadmap-risks.md) | P0 范围、里程碑与出口条件、风险登记册、验收指标、上线清单 | 全员、项目管理 |

建议阅读顺序：README → 01 → 00 → 02/03 → 04/05/06 → 07/08/09 → 10。

## 3. P0 范围速览

**P0 必达**

- 多租户（共享集群、schema 隔离 + PostgreSQL RLS）、OIDC SSO、RBAC + 轻量 ABAC、审计日志
- 四类场景：知识问答（RAG + 引用）、客服（渠道 + 人工接管）、报表生成（SQL/代码工具 + 文件产物）、通用助手（工具 + 记忆）
- Agent 单体和团队（Supervisor/Pipeline）两种编排；会话持久化、跨副本恢复、长任务断点续跑
- 模型网关：多供应商路由、租户/Agent/用户三级配额、token 成本计量、私有模型（vLLM/OpenAI 兼容）
- MCP 注册与治理：连接器生命周期、工具级 allow/approval/deny、凭据托管、调用审计
- 渠道：Web 聊天（SSE）、飞书、企业微信；微信客服/公众号作为 P0 可选（取决于账号资质）
- 可观测性：OpenTelemetry 全链路、Prometheus 指标、按租户成本与用量看板

**P0 不做（只预留扩展位）**

- 应用构建器的实际构建与托管（页面 DSL、应用运行时、一键部署）——只冻结应用模型、DDL、REST 契约与 SPI
- 每租户独立数据库/集群、跨区域容灾、计费支付、模型微调、开放插件市场
- 自动生成智能体团队（Auto Team）、A2A 跨平台互通、OT 域直连
- Kafka、Service Mesh、OPA、独立向量数据库（按容量阈值再引入）

## 4. 关键决策摘要

| 编号 | 决策 | 一句话理由 | 主要代价 |
| --- | --- | --- | --- |
| D1 | 运行时内核复用 agentscope-java，不自研 ReAct/Harness | 事件流、权限、沙箱、编排已生产验证，显著降低自研成本与长尾风险 | 受上游版本节奏约束，需要适配层 |
| D2 | 控制面与数据面分进程，共 4 个 Java 服务 | 安全边界清晰，运行时/网关/渠道可独立扩缩容 | 多 3 个部署单元与内部 API |
| D3 | 单 PostgreSQL 集群，按服务分 schema + RLS 行级隔离 | 兼顾隔离与 P0 运维成本，可平滑演进到独立库 | RLS 依赖连接上下文，需强测试 |
| D4 | 向量检索先用 pgvector，抽象 RetrievalPort | 少一个中间件，事务一致性好 | 千万级 chunk 后需迁移 |
| D5 | 长任务自研 Run/Task 状态机，等待 agentscope-durable GA 替换 | 2.1 Durable 仍在开发，P0 不能押注 | 需自建租约、检查点、幂等 |
| D6 | 模型网关自研，Provider Adapter 复用 agentscope 扩展 | 配额/计量/BYOK 是平台核心资产 | 多一层代理与故障点 |
| D7 | MCP 客户端复用 agentscope/mcp-core，治理面自研 | 协议实现稳定，治理是差异化 | 需要版本跟随 MCP 规范 |
| D8 | 渠道连接器复用 agentscope-extensions-channel，统一映射自研 | 飞书/企微/微信协议细节已封装 | 渠道 API 变更需跟进上游 |
| D9 | Redis Streams + PostgreSQL Outbox，P0 不引入 Kafka | 降低运维复杂度，满足 P0 吞吐 | 跨区域/高吞吐场景需替换 |
| D10 | 策略引擎内置（RBAC + ABAC 规则），P1 可替换 OPA | P0 策略规模小，避免多一个组件 | 策略语言能力有限 |
| D11 | SSO 以 OIDC 为主，SAML 经 Keycloak broker | 覆盖主流企业 IdP，接入成本低 | 多一个可选组件 |
| D12 | 不 fork agentscope；只通过公开扩展点与适配层 | 降低升级成本，保留上游安全修复 | 个别能力需绕行实现 |

完整决策记录见 [00-architecture-decisions.md](./00-architecture-decisions.md)。

## 5. 关键数字（P0 目标，需压测校准）

| 指标 | P0 目标 |
| --- | --- |
| 平台可用性 | 99.9%（单区域），计划内发布零中断 |
| 首 token 延迟 | p95 ≤ 2.5s（国内模型、非冷启动、无长排队） |
| 流式断线恢复 | 客户端带 `Last-Event-ID` 重连，5s 内从断点续传 |
| 平台并发会话 | 2,000 活跃会话；单租户 200（可配额调整） |
| Run 恢复 | 运行时实例被杀后，30s 内被其他副本接管并续跑 |
| 审计完整性 | 写入成功率 99.99%，跨租户读取 0 例 |
| 用量计量误差 | 与供应商账单偏差 ≤ 2%（按月对账） |
| 数据恢复 | RPO ≤ 5min，RTO ≤ 30min（PostgreSQL PITR + 对象存储版本化） |

## 6. 假设与待确认（阻塞项）

以下信息会影响技术选型细节，需要在 M0 里程碑前确认：

1. **部署环境**：公有云（阿里云/腾讯云/AWS）、私有云还是信创环境？K8s 版本、GPU 资源、是否允许公网出口。
2. **企业 IdP**：AD/LDAP、飞书/钉钉扫码、Keycloak，还是自建 OIDC？是否需要 SAML 与 SCIM。
3. **模型供给**：使用哪些公有云模型（通义/DeepSeek/Kimi/GLM/Claude），是否有私有化 vLLM 集群及 GPU 规模。
4. **微信形态**：企业微信应用、微信客服、公众号还是小程序？公众号/客服受资质与 48 小时会话窗口限制。
5. **合规要求**：等保级别、数据驻留地域、审计留存年限、个人信息出境限制、是否需私有化交付。
6. **租户规模**：首批租户数、单租户用户数、峰值并发与日均 token 预算。
7. **交付形态**：SaaS 多租户、专属实例，还是两者都要（影响隔离等级与部署自动化）。

未确认前，本文按「单区域公有云 K8s + 共享 PostgreSQL + OIDC + 通义/DeepSeek + 企业微信/飞书」设计。

## 7. 术语

| 术语 | 含义 |
| --- | --- |
| Tenant | 企业租户，计费、配额、数据隔离的最小边界 |
| Agent | 智能体定义（提示词、模型策略、工具、记忆、沙箱配置）及其不可变版本 |
| Team | 多智能体团队，含拓扑（Supervisor/Pipeline）与成员角色 |
| Session | 用户与 Agent/Team 的长期会话，跨 Run 持久化 |
| Run | 一次任务执行，可包含多轮 Turn，是恢复、计量、审计的单位 |
| Turn | 一次「模型推理 + 工具行动」循环 |
| Channel | 飞书、企业微信、微信、Web 等消息渠道 |
| ChannelAccount | 租户在某渠道上的机器人/应用实例 |
| MCP Server | 通过 Model Context Protocol 暴露工具的外部系统连接器 |
| Tool Policy | 工具级三态策略：allow / approval / deny |
| Artifact | Run 产出的文件、报表、图片等，落对象存储并签发临时 URL |
| Control Plane | 配置与管理面（租户、Agent 注册、MCP 注册、渠道配置、应用） |
| Data Plane | 执行面（会话、Run、工具、模型调用、消息收发） |

## 8. 文档维护约定

- 架构变更先改 ADR 再改设计文档，PR 中标注影响的 ADR 编号。
- 接口契约以 `08-data-model-api.md` 为准；实现落地后由 OpenAPI 文件反向校验。
- 所有容量、延迟、成本数字都标注「目标/实测」，避免把假设当结论。
- 本文档只描述 P0 与已规划的 P1 扩展位，不写未立项的远期细节。

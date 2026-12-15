# 04 模型网关

## 1. 定位与边界

`forge-model-gateway` 是平台所有模型调用的**唯一出口**，承担多模型路由、租户配额、成本计量、凭据托管与私有模型接入。

**做**：统一 OpenAI 兼容协议、别名路由、权重/优先级/故障转移、限流与配额、token 计量与成本归集、供应商密钥托管、私有模型健康检查、请求级可观测。

**不做**：不存会话与提示词正文、不做业务鉴权（只校验内部服务令牌与租户声明）、不做模型训练/微调、不做内容审核的最终裁决（P0 只预留 hook）。

## 2. 架构

```mermaid
flowchart LR
    RT["forge-runtime"] -->|内部 JWT + 租户/Agent/Run| GW["forge-model-gateway"]
    WK["runtime-worker"] --> GW
    GW --> Router["Router<br/>别名/权重/降级"]
    Router --> Quota["Quota & RateLimit<br/>Redis Lua"]
    Router --> Meter["UsageMeter<br/>token/成本"]
    Router --> Cred["CredentialBroker<br/>KMS 解密"]
    Router --> Breaker["CircuitBreaker<br/>健康分"]
    Router --> Prov["Provider Adapter<br/>DashScope / OpenAI / Anthropic / Gemini"]
    Router --> Private["Private Adapter<br/>vLLM / Ollama / OpenAI 兼容"]
    Prov --> Cloud["公有云模型 API"]
    Private --> VPC["VPC 内私有推理集群"]
    Meter --> PG[("gw.usage_record")]
    Quota --> Redis[("Redis")]
    Cred --> KMS["KMS"]
```

## 3. 模型路由

### 3.1 路由抽象

运行时只引用**别名（alias）**，不直接写供应商模型名。别名由平台或租户配置；配置存放在控制面 `cp.model_route`，网关通过内部 API 拉取并缓存 30 秒，发布时通过失效事件刷新。示例如下：

```yaml
alias: forge-standard
description: 通用对话默认路由
strategy: priority-weighted        # priority / weighted / cost-aware
routes:
  - provider: dashscope
    model: qwen-plus
    priority: 10
    weight: 50
    capabilities: [chat, tool_call, json]
    contextWindow: 131072
    maxOutput: 8192
  - provider: deepseek
    model: deepseek-chat
    priority: 20
    weight: 30
    capabilities: [chat, tool_call, json]
    contextWindow: 65536
    maxOutput: 8192
  - provider: openai
    model: gpt-4.1-mini
    priority: 30
    weight: 20
    capabilities: [chat, tool_call, json, vision]
    contextWindow: 131072
    maxOutput: 8192
fallback:
  - alias: forge-economy
limits:
  maxInputTokens: 120000
  maxOutputTokens: 4096
  requestTimeoutSeconds: 120
```

> 第三家供应商按客户实际可用性选择（OpenAI/Azure OpenAI/Anthropic 等），路由配置不写死在代码中。

内置别名（P0）：

| 别名 | 用途 | 默认路由 |
| --- | --- | --- |
| `forge-standard` | 通用对话/客服 | qwen-plus → deepseek-chat → gpt-4.1-mini |
| `forge-reasoning` | 复杂规划/报表 | qwen-max / deepseek-reasoner |
| `forge-economy` | 摘要、分类、记忆抽取 | qwen-turbo |
| `forge-embedding` | 向量化 | text-embedding-v3 / bge-m3 |
| `forge-rerank` | 重排 | bge-reranker |
| `forge-vision` | 图片理解 | qwen-vl-max |
| `forge-private` | 私有化模型 | vLLM 集群 |

### 3.2 路由决策

```text
1. 校验租户是否被允许使用该别名（套餐/白名单）
2. 过滤不满足能力的路由（tool_call / json / vision / 上下文长度）
3. 过滤不健康路由（熔断打开、健康检查失败）
4. 按策略排序：priority 升序 → 同优先级按 weight 加权随机
5. 选择路由，预扣配额
6. 调用；失败按「同 provider 重试 1 次 → 下一个路由 → fallback 别名」降级
7. 结算配额与用量，记录最终路由与降级路径
```

**熔断**：滑动窗口 20 次请求，错误率 > 50% 或连续 5 次超时 → 打开 30s → 半开放 3 个探测请求 → 成功则关闭。熔断状态按 `provider + model + region` 维度隔离，避免一个模型拖垮全部。

**幂等**：请求带 `X-Forge-Request-Id`；同一 ID 在 60s 内重复到达直接返回缓存结果（非流式），流式请求不缓存。

## 4. 配额与限流

### 4.1 维度

| 维度 | 粒度 | 默认策略 |
| --- | --- | --- |
| 请求速率 | 租户 / Agent / 用户 | 600 RPM（租户），60 RPM（用户） |
| Token 速率 | 租户 / 模型别名 | 200K TPM |
| 并发 | 租户 | 50 并发请求 |
| 日/月 token 预算 | 租户 / Agent / 用户 | 按套餐，超限拒绝或降级 |
| 日/月成本预算 | 租户 | 按合同，80% 告警，100% 拒绝 |
| 单请求上限 | 请求 | 输入 ≤ 上下文 90%，输出 ≤ 配置 |

### 4.2 算法

- **速率**：Redis Lua 令牌桶，原子扣减，返回剩余量与重置时间；key 带租户前缀，集群模式使用 hash tag 保证同槽。
- **并发**：Redis 信号量（ZSET + 过期时间），请求结束释放；进程崩溃由 TTL 兜底。
- **预算**：`gw.quota_counter` 按 `tenant + subject + period` 累加，预扣（按 maxOutput 估算）+ 结算（实际 usage）差额回补。
- **降级**：预算接近上限时，路由自动切到 `forge-economy`（可配置 `onBudgetExceeded: downgrade|reject`）。

超限响应：

```http
HTTP/1.1 429 Too Many Requests
Retry-After: 30
X-Forge-Quota-Scope: tenant
X-Forge-Quota-Reset: 2026-12-16T00:00:00Z

{"error":{"message":"租户日 token 配额已用尽","type":"quota_exceeded","code":"TENANT_TOKEN_BUDGET_EXCEEDED"}}
```

**预扣与结算一致性**：请求开始预扣、结束结算；worker 崩溃时由 reconciler 扫描 `gw.request_lease` 超时记录，按已上报 usage 或估算值结算，避免长期占用额度。

## 5. 成本计量

### 5.1 用量记录

```json
{
  "requestId": "req_01J8Z...",
  "tenantId": "t_01J8Z1AA",
  "agentId": "cs-assistant",
  "agentVersionId": "av_01J8Z...",
  "runId": "run_01J8Z...",
  "userId": "u_01J8Z...",
  "alias": "forge-standard",
  "provider": "dashscope",
  "model": "qwen-plus",
  "inputTokens": 1820,
  "cachedInputTokens": 0,
  "outputTokens": 436,
  "reasoningTokens": 0,
  "priceVersion": "2026-12-01",
  "cost": 0.0126,
  "currency": "CNY",
  "latencyMs": 1830,
  "ttftMs": 620,
  "status": "success",
  "fallbackCount": 0,
  "estimated": false,
  "createdAt": "2026-12-15T10:00:00Z"
}
```

- 价格表 `gw.model_price` 带 `effective_from`，历史记录存 `price_version`，改价不影响历史账单。
- 缓存命中 token 单独计价；推理模型 `reasoningTokens` 单独统计。
- 流式请求优先使用供应商返回的 usage（如 `stream_options.include_usage`）；不返回时用 tokenizer 估算并标 `estimated=true`，对账时以供应商账单为准修正。
- 月度对账：拉取供应商账单 → 按 provider/model 聚合 → 与 `gw.usage_record` 比对 → 偏差 > 2% 告警并输出差异明细。

### 5.2 成本归集

- 主维度：租户、Agent、模型别名、渠道。
- 辅助维度：用户、团队、Run、场景标签（`cost_center`）。
- 对外报表：日/月用量、成本趋势、Top Agent、异常调用（高 token、高失败率）。
- 运行时在 Run 结束时读取网关汇总，写入 `rt.run.cost`，用于单次任务成本展示与预算熔断。

## 6. 私有模型接入

### 6.1 接入方式

| 方式 | 协议 | 适用 |
| --- | --- | --- |
| vLLM / SGLang | OpenAI 兼容 `/v1/chat/completions` | 主流私有化推理 |
| Ollama | OpenAI 兼容或原生 | 小模型/开发环境 |
| 企业自建网关 | OpenAI 兼容 | 已有模型平台 |
| 专有 SDK | 自定义 Adapter | 特殊供应商 |

### 6.2 接入要求

- 端点必须在 VPC/专线内，网关通过固定出口访问；禁止私模流量走公网。
- 注册时提供：别名、端点、模型名、上下文窗口、能力标签、并发上限、健康检查路径。
- 健康检查：`GET /health` 或 `/v1/models`，30s 一次；连续 3 次失败标记 unhealthy 并从路由摘除。
- 容量保护：按实例并发上限做信号量，超出排队或拒绝；P0 不做自动扩缩容（由基础设施侧负责）。
- 数据驻留：模型配置带 `region`，租户可选择「仅使用境内模型」；网关强制校验。

### 6.3 私有模型与公有云混跑

- 同一别名可同时挂私有与公有路由，按 `priority` 优先私有，私有不可用时降级公有（租户可关闭降级以满足合规）。
- 敏感租户可配置 `egressPolicy: private-only`，禁止任何公有云模型调用。

## 7. 凭据与 BYOK

| 模式 | 说明 |
| --- | --- |
| 平台托管 | 平台统一采购，租户按 token 计费；密钥由平台 KMS 管理 |
| 租户 BYOK | 租户提供自己的供应商 Key，用量仍计量但不计费或按约定折扣 |
| 私有模型 | 内网端点 + 可选 mTLS 证书，无公网密钥 |

- 凭据使用 AES-256-GCM 信封加密：KMS 主密钥加密数据密钥，数据密钥加密凭据；解密仅在请求瞬间发生，内存中不留存超过请求生命周期。
- 密钥永不写入日志、事件、审计；错误信息只返回 `credential_invalid`。
- 支持轮换：新旧密钥并存 24 小时，验证新密钥可用后停用旧密钥。
- 租户管理员可在控制台查看「密钥指纹」（后 4 位）与最近使用时间，不能回显明文。

## 8. API 契约

### 8.1 对外（内网）OpenAI 兼容

```http
POST /v1/chat/completions
Authorization: Bearer <internal-service-token>
X-Forge-Tenant: t_01J8Z1AA
X-Forge-Agent-Id: cs-assistant
X-Forge-Agent-Version: av_01J8Z...
X-Forge-Run-Id: run_01J8Z...
X-Forge-User-Id: u_01J8Z...
X-Forge-Request-Id: req_01J8Z...
Content-Type: application/json

{
  "model": "forge-standard",
  "messages": [{"role": "user", "content": "帮我查一下退款政策"}],
  "stream": true,
  "stream_options": {"include_usage": true},
  "temperature": 0.2,
  "max_tokens": 2048,
  "tools": [],
  "response_format": {"type": "text"}
}
```

响应头：

```http
X-Forge-Request-Id: req_01J8Z...
X-Forge-Model: dashscope/qwen-plus
X-Forge-Cost: 0.0126
X-Forge-Trace-Id: 4bf92f3577b34da6
```

流式响应为标准 SSE `data: {...}`，最后一帧包含 `usage`；网关在流结束后异步写用量记录，不阻塞响应。

### 8.2 其他端点

| 端点 | 说明 |
| --- | --- |
| `POST /v1/embeddings` | 文本向量化，支持批量 ≤ 64 |
| `POST /v1/rerank` | 重排，返回分数与索引 |
| `GET /v1/models` | 返回当前租户可用别名与能力（不暴露供应商密钥与内部路由） |
| `GET /internal/v1/usage?tenantId&from&to` | 运行时/控制台查询汇总 |
| `POST /internal/v1/provider-credentials/{id}:validate` | 供应商凭据校验（仅控制面） |

### 8.3 错误映射

| 上游错误 | 网关返回 | 运行时行为 |
| --- | --- | --- |
| 401/403 | `provider_auth_failed`（500，不暴露细节） | 告警，切换路由 |
| 429 | `provider_rate_limited`（429 + Retry-After） | 退避重试/降级 |
| 5xx/超时 | `provider_unavailable`（503） | 熔断 + 降级 |
| 上下文超限 | `context_length_exceeded`（400） | 压缩后重试或换模型 |
| 内容审核拒绝 | `content_filtered`（400） | 提示用户改写 |
| 配额超限 | `quota_exceeded`（429） | 提示配额与重置时间 |

## 9. 缓存与优化

- **Prompt Caching**：透传供应商缓存能力（Anthropic/通义等），系统提示与工具定义保持稳定前缀，提高命中率。
- **结果缓存（P1）**：仅对 `temperature=0` 且无工具调用的请求做语义缓存，键含租户与权限指纹，TTL ≤ 10 分钟。
- **批量 embedding**：摄取流水线批量调用，降低单位成本。
- **降级策略**：高峰期对 `forge-economy` 限流放宽，对 `forge-reasoning` 加严，保护整体可用性。

## 10. 安全

- 网关只接受内部服务令牌，校验 `aud=forge-model-gateway` 与来源 NetworkPolicy；公网不可达。
- 请求日志默认不记录 messages 正文；排障采样需租户授权并脱敏，保留 ≤ 7 天。
- 输出大小限制、最大 token、超时强制约束，防止资源耗尽。
- 供应商区域白名单：按租户 `dataResidency` 过滤路由。
- P1：在网关前置提示注入检测与 PII 脱敏（与运行时中间件二选一，避免重复开销）。

## 11. 可观测性

| 指标 | 说明 |
| --- | --- |
| `forge_gw_requests_total{tenant,alias,provider,status}` | 请求量与错误率 |
| `forge_gw_ttft_seconds` | 首 token 延迟直方图 |
| `forge_gw_tokens_total{tenant,model,type}` | 输入/输出/缓存 token |
| `forge_gw_cost_total{tenant,model}` | 成本累计 |
| `forge_gw_fallback_total` | 降级次数 |
| `forge_gw_circuit_state{provider,model}` | 熔断状态 |
| `forge_gw_quota_rejected_total{scope}` | 配额拒绝 |

告警：5xx 比例 > 2%、TTFT p95 > 5s、单租户成本日增 > 50%、熔断打开、对账偏差 > 2%。

## 12. P0 范围与演进

**P0**：OpenAI 兼容 chat/embeddings/rerank、别名路由、优先级 + 权重、熔断降级、三级配额、成本计量与对账、BYOK、vLLM 私有模型、请求级追踪。

**P1**：语义缓存、成本感知路由（实时价格/延迟）、多区域路由与数据驻留、内容安全前置、模型评测与灰度发布。

**待确认**：是否需要按「输入/输出/缓存」分别定价；是否需要支持供应商原生协议（非 OpenAI 兼容）；GPU 容量与私有模型并发上限。

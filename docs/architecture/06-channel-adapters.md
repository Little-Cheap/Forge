# 06 渠道适配层

## 1. 目标

让同一套 Agent 能力接入 Web、飞书、企业微信、微信等渠道，并保证：**身份可映射、会话可延续、消息不重复、回复符合渠道限制、全链路可审计**。

**P0**：Web 聊天（SSE）、飞书、企业微信；微信客服/公众号作为可选（取决于账号资质）。
**P1**：钉钉、邮件、企业微信外部群、小程序；更多消息类型与卡片交互。

## 2. 架构

```mermaid
flowchart TB
    subgraph Channels["渠道"]
        FS["飞书"]
        WEC["企业微信"]
        WX["微信客服/公众号"]
        WEB["Web 控制台"]
    end

    subgraph CG["forge-channel-gateway"]
        Adapters["ChannelAdapter<br/>验签/解析/发送"]
        Norm["MessageNormalizer<br/>统一消息模型"]
        Identity["IdentityMapper<br/>身份绑定"]
        Conv["ConversationMapper<br/>会话映射"]
        Dedup["Deduplicator<br/>幂等去重"]
        RL["RateLimiter<br/>渠道配额"]
        Outbox["OutboundOutbox<br/>发送重试"]
        Handoff["HandoffService<br/>人工接管"]
    end

    FS --> Adapters
    WEC --> Adapters
    WX --> Adapters
    WEB --> Adapters
    Adapters --> Norm
    Norm --> Identity
    Identity --> Conv
    Conv --> Dedup
    Dedup --> RL
    RL --> RT["forge-runtime"]
    RT --> Outbox
    Outbox --> Adapters
```

渠道网关无状态，Webhook 与出站发送可独立扩容；所有入站消息先落 `ch.inbound_message` 再做后续处理，保证可追溯与可重放。

## 3. 统一消息模型

### 3.1 入站

```json
{
  "messageId": "chm_01J8Z...",
  "tenantId": "t_01J8Z1AA",
  "channelAccountId": "cha_01J8Z...",
  "channelType": "feishu",
  "externalMessageId": "om_xxx",
  "externalConversationId": "oc_xxx",
  "conversationType": "p2p",
  "externalUserId": "ou_xxx",
  "text": "帮我查一下退款政策",
  "attachments": [
    { "type": "image", "url": "https://...", "mimeType": "image/png", "size": 182734 }
  ],
  "mentions": [{ "externalUserId": "ou_bot", "isBot": true }],
  "replyTo": null,
  "receivedAt": "2026-12-15T10:00:00Z",
  "raw": { "ref": "s3://forge-prod/t_.../channel/2026/12/raw_xxx.json" }
}
```

- 正文统一为纯文本 + 附件引用；富文本先降级为文本，保留原始 payload 引用。
- `raw` 只存对象存储，数据库存引用，避免大字段拖慢查询。
- 附件先转存对象存储，再交给运行时；禁止运行时直接拉取渠道临时 URL。

### 3.2 出站

```json
{
  "outboundId": "out_01J8Z...",
  "tenantId": "t_01J8Z1AA",
  "channelAccountId": "cha_01J8Z...",
  "externalConversationId": "oc_xxx",
  "replyToMessageId": "om_xxx",
  "format": "markdown",
  "content": "退款政策如下……",
  "citations": [
    { "title": "退款政策 v3", "url": "https://forge.example.com/docs/..." }
  ],
  "artifacts": [
    { "name": "销售报表.xlsx", "url": "https://...预签名...", "expiresAt": "..." }
  ],
  "actions": [
    { "type": "approval", "approvalId": "apr_01J8Z...", "label": "批准创建工单" }
  ]
}
```

出站消息由适配器按渠道能力降级：Markdown → 飞书卡片 / 企微 Markdown / 微信纯文本；卡片交互 → 回传 approval 决策。

## 4. 渠道能力矩阵

| 能力 | 飞书 | 企业微信 | 微信客服 | 公众号 | Web |
| --- | --- | --- | --- | --- | --- |
| 认证 | App ID/Secret、事件订阅 | CorpID/Secret/AgentId | AppID/Secret | AppID/Secret | 平台 JWT |
| 回调验签 | Verification Token + Encrypt Key | 签名 + AES 消息加密 | 签名 | 签名（XML） | N/A |
| ACK 时限 | 3s | 5s | 5s | 5s | 即时 |
| 主动回复窗口 | 长期（应用消息） | 长期（应用消息） | 48h 客服窗口 | 48h 客服消息 | 无限制 |
| 流式 | 不支持，卡片更新 | 不支持 | 不支持 | 不支持 | SSE |
| 富文本 | 卡片/Markdown | Markdown | 文本/图文 | 文本/图文 | 完全支持 |
| 群聊 | 支持，需 @ | 支持 | 不支持 | 不支持 | N/A |
| 附件 | 图片/文件 | 图片/文件/语音 | 图片/文件 | 图片/语音 | 任意 |
| 身份标识 | open_id / union_id | userid | openid / unionid | openid / unionid | userId |

> 具体频率与字段以各平台当期文档为准；网关侧统一做令牌桶与队列削峰，不把平台限制散落在业务代码。

## 5. 回调、验签与幂等

### 5.1 入站流程

```mermaid
sequenceDiagram
    autonumber
    participant P as 渠道平台
    participant CG as channel-gateway
    participant DB as ch schema
    participant RT as runtime
    P->>CG: POST /channels/feishu/{accountKey}/events
    CG->>CG: 校验签名/时间戳/nonce，解密 payload
    CG->>DB: 插入 inbound_message（external_message_id 唯一）
    alt 重复消息
        DB-->>CG: 唯一键冲突
        CG-->>P: 200（幂等）
    else 新消息
        CG->>CG: 规范化 + 身份映射 + 会话映射
        CG->>RT: POST /internal/v1/runs
        CG-->>P: 200/202（平台要求时限内）
        RT-->>CG: 事件流（异步）
        CG->>P: 主动消息/卡片更新
    end
```

- **先落库再处理**：即使后续失败，也能重放；`external_message_id` 唯一约束保证幂等。
- **快速 ACK**：平台要求 3–5 秒内响应，网关只做验签、落库、入队，不做推理。
- **回调 URL 验证**：飞书 `challenge`、企微 `echostr` 按平台协议原样返回。
- **重放保护**：时间戳偏差 > 5 分钟拒绝；nonce 在 Redis 去重（TTL 10 分钟）。
- **报文大小**：限制 1MB；附件走下载接口，不放在回调体。

### 5.2 出站可靠性

- 出站写 `ch.outbound_message`（状态 `PENDING`），由 Outbox Worker 发送。
- 失败按 1s/5s/30s 退避重试，最多 5 次；仍失败进死信并告警。
- 发送幂等：渠道支持客户端消息 ID 时透传；不支持时按 `outboundId` 去重。
- 顺序：同一会话内串行发送，避免平台乱序；跨会话并行。

## 6. 身份映射

### 6.1 标识差异

| 渠道 | 用户标识 | 跨应用 | 说明 |
| --- | --- | --- | --- |
| 飞书 | `open_id`（应用内）、`union_id`（开发者内） | union_id | 同一用户在不同应用 open_id 不同 |
| 企业微信 | `userid`（企业内） | 企业内唯一 | 可由通讯录同步 |
| 微信客服/公众号 | `openid`（应用内）、`unionid`（开放平台） | unionid | 需绑定开放平台 |
| Web | 平台 `userId` | 全局 | SSO 登录 |

### 6.2 绑定流程

```mermaid
flowchart TD
    A["收到消息 externalUserId"] --> B{"已绑定?"}
    B -- 是 --> C["使用平台 userId 与会话"]
    B -- 否 --> D{"渠道身份可信且可自动匹配?"}
    D -- 是 --> E["按邮箱/工号匹配平台用户，自动绑定"]
    D -- 否 --> F["创建访客身份（受限 Agent/配额）"]
    F --> G["回复引导绑定：一次性链接 + 验证码"]
    G --> H["用户 SSO 登录后确认绑定"]
    H --> I["写入 channel_identity，合并访客会话（可选）"]
```

- 自动匹配仅限企业自建应用（飞书/企微通讯录可信）；公众号/微信客服默认访客，需显式绑定。
- 绑定关系租户隔离：同一微信 openid 在不同租户下是不同身份。
- 解绑/离职：IdP 停用触发解绑，历史会话保留但不可继续；访客数据按保留策略清理。
- 一个平台用户可绑定多个渠道身份；一个渠道身份在同一租户内只能绑定一个平台用户。

### 6.3 访客策略

- 可用 Agent 由租户配置（通常仅 FAQ 类）。
- 每日消息数、附件大小、会话时长受限。
- 不写入长期记忆；会话保留 7 天（可配置）。
- 涉及个人信息或业务操作时强制引导绑定/登录。

## 7. 会话映射

| 场景 | Session Key | 说明 |
| --- | --- | --- |
| 飞书单聊 | `tenant + account + p2p + open_id + agentKey` | 一人一 Agent 一会话 |
| 飞书群聊 | `tenant + account + group + chat_id + agentKey` | 群内共享上下文；记忆按用户隔离 |
| 企微单聊 | `tenant + account + p2p + userid + agentKey` | 同上 |
| 微信客服 | `tenant + account + p2p + openid + agentKey` | 48h 窗口内可主动回复 |
| Web | `tenant + web + userId + agentKey` | 控制台会话，可多开 |

规则：

- **群聊触发**：仅 @机器人 或回复机器人消息时触发，避免噪声；群内上下文包含最近 N 条相关消息（受隐私策略限制）。
- **线程**：飞书话题群按 `thread_id` 细分会话；不支持线程的渠道按消息 `replyTo` 聚合。
- **会话切换 Agent**：同一外部会话切 Agent 时创建新 Session，保留旧会话可查。
- **并发**：同一会话同一时刻只允许一个活跃 Run；新消息进入 `run_input` 队列（steering）或排队等待。
- **会话归档**：超过 N 天无活动自动归档；用户再次发言时创建新会话并携带摘要。

## 8. 回复策略

### 8.1 流式与分段

| 渠道 | 策略 |
| --- | --- |
| Web | SSE 逐 token 推送；Markdown 渲染；工具调用卡片实时更新 |
| 飞书 | 先发「正在处理」卡片，按 1.5s 节流更新卡片正文；结束后替换为最终卡片（含引用/按钮） |
| 企业微信 | 5s 内先回「已收到」，再通过应用消息推送分段结果；单条长度受限，按段落切分 |
| 微信客服 | 5s 内被动回复「正在处理」，随后在 48h 窗口内主动推送；超窗口提示用户重新发起 |
| 公众号 | 5s 内被动回复；超时使用客服消息（需认证服务号） |

分段原则：按句子/段落边界切分，不切断 Markdown 代码块；每条附序号（如「1/3」）；最后一条包含引用与产物链接。

### 8.2 引用与产物

- 知识问答必须带引用：文档标题 + 可访问链接（控制台深链，需登录）。
- 文件产物用预签名 URL，有效期 10 分钟；渠道不支持文件时给下载说明。
- 长文本超出渠道限制时，生成 Markdown/PDF 产物并给链接。

### 8.3 卡片交互

- 飞书卡片按钮：批准/拒绝审批、查看详情、转人工、重新生成。
- 回调走 `card.action.trigger`，验签后映射到 `approval` 或 `run` 操作；响应必须在 3s 内，复杂操作异步。
- 卡片状态更新需幂等，避免重复点击导致重复审批。

## 9. 限流、排队与人工接管

### 9.1 限流

| 维度 | 策略 |
| --- | --- |
| 单用户 | 10 条/分钟，超出提示稍后 |
| 单会话 | 同时 1 个活跃 Run，其余排队（最多 3） |
| 单租户渠道 | 按套餐 QPS，网关令牌桶 |
| 平台 | 按渠道分别限流，防止单一渠道拖垮整体 |

排队时回复「前面还有 N 个请求」；超过队列上限直接拒绝并提示。

### 9.2 人工接管

```mermaid
stateDiagram-v2
    state "AI 服务" as ai
    state "待接管" as handoff_requested
    state "人工接管" as human
    state "已关闭" as closed
    [*] --> ai
    ai --> handoff_requested: 用户要求/低置信度/高风险
    handoff_requested --> human: 客服接入
    human --> ai: 结束接管
    human --> closed: 会话结束
    ai --> closed: 超时归档
```

- 触发：用户说「转人工」、Agent 置信度低、涉及退款/投诉等高风险意图、工具审批超时。
- 接管期间 AI 静默，消息路由到客服工作台（控制台）；客服可查看完整会话与引用。
- 客服可调用「建议回复」（AI 生成草稿，人工确认后发送）。
- 结束接管后 AI 恢复，携带人工阶段摘要。
- 全流程记录接管人、时间、原因，纳入质检与审计。

## 10. 安全与合规

- **验签失败一律拒绝**，不返回详细原因；记录来源 IP 与错误码。
- **不信任回调内容**：所有字段做类型/长度校验；富文本解析禁用外部实体（XXE）。
- **附件安全**：下载后做类型嗅探、大小限制、病毒扫描（P1）；图片去除 EXIF；文件名不落磁盘路径。
- **令牌安全**：渠道 access token 加密缓存，刷新失败告警；禁止打印到日志。
- **隐私**：群聊上下文采集需租户告知；访客数据不用于训练；支持按用户删除会话与记忆。
- **审计**：消息收发记录元数据（不含正文全文），敏感操作（绑定、接管、导出）单独审计。

## 11. 测试与运维

| 类型 | 方法 |
| --- | --- |
| 契约测试 | 录制各渠道真实回调样本，回放验证解析与验签 |
| 沙箱联调 | 飞书/企微测试企业、微信测试号；禁止用生产账号做自动化测试 |
| 幂等测试 | 同一 `external_message_id` 重放 10 次，只产生 1 个 Run |
| 限流测试 | 突发 10 倍流量，验证排队/拒绝与恢复 |
| 故障演练 | 渠道 API 超时、token 失效、回调乱序 |
| 巡检 | token 有效期、回调失败率、出站死信、会话积压 |

**待确认**：微信具体形态（客服/公众号/小程序）与账号资质；是否使用企业自建应用（影响自动身份匹配）；群聊是否允许 Agent 读取历史消息；是否需要渠道级内容审核。

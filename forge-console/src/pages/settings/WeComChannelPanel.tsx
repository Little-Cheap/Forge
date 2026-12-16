import { useEffect, useState } from 'react';
import {
  CheckCircleOutlined,
  CloseCircleOutlined,
  CopyOutlined,
  ExperimentOutlined,
  ReloadOutlined,
  SaveOutlined,
  SendOutlined,
  WechatWorkOutlined,
} from '@ant-design/icons';
import {
  Alert,
  App,
  Button,
  Card,
  Descriptions,
  Divider,
  Form,
  Input,
  InputNumber,
  Select,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import { describeApiError } from '@/api/client';
import {
  useSaveWeComChannelApp,
  useWeComChannelApp,
  useWeComChannelSelfcheck,
  useWeComChannelStatus,
  useWeComChannelTestSend,
} from '@/api/queries';
import type { ChannelTestSendResult, WeComAppView } from '@/api/types';
import { ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';
import {
  CHANNEL_CHECK_STATUS_LABELS,
  channelStatusColor,
  channelStatusLabel,
  unboundPolicyLabel,
} from '@/lib/labels';

interface WeComFormValues {
  name?: string;
  corpId: string;
  agentId: number;
  secret?: string;
  token?: string;
  encodingAesKey?: string;
  publicBaseUrl?: string;
  botName?: string;
  welcomeText?: string;
  agentKey?: string;
  unboundPolicy: 'guide' | 'public_only' | 'open';
  autoBind: boolean;
  groupAuthRequired: boolean;
  allowedGroupIds?: string[];
}

interface TestFormValues {
  toUser?: string;
  chatId?: string;
  format: 'text' | 'markdown' | 'template_card';
  text?: string;
}

const CONFIGURED_LABEL = '已配置（留空不修改）';

function toFormValues(app: WeComAppView): WeComFormValues {
  return {
    name: app.name,
    corpId: app.corpId ?? '',
    agentId: app.agentId ?? 0,
    secret: undefined,
    token: undefined,
    encodingAesKey: undefined,
    publicBaseUrl: app.publicBaseUrl ?? '',
    botName: app.botName,
    welcomeText: app.welcomeText ?? '',
    agentKey: app.agentKey,
    unboundPolicy: app.unboundPolicy ?? 'guide',
    autoBind: app.autoBind,
    groupAuthRequired: app.groupAuthRequired,
    allowedGroupIds: app.allowedGroupIds ?? [],
  };
}

const EMPTY_VIEW: WeComAppView = {
  accountKey: 'wecom',
  name: '企业微信自建应用',
  corpId: null,
  agentId: null,
  status: 'not_configured',
  configured: false,
  enabled: false,
  secretConfigured: false,
  tokenConfigured: false,
  encodingAesKeyConfigured: false,
  secretMasked: null,
  tokenMasked: null,
  encodingAesKeyMasked: null,
  callbackUrl: '',
  publicBaseUrl: null,
  encryptionKeyReady: true,
  autoBind: true,
  unboundPolicy: 'guide',
  groupAuthRequired: false,
  allowedGroupIds: [],
  agentKey: 'default',
  botName: 'Forge助手',
  welcomeText: null,
  lastEventAt: null,
  lastVerifiedAt: null,
  lastError: null,
  updatedAt: null,
};

export function WeComChannelPanel() {
  const { message } = App.useApp();
  const appQuery = useWeComChannelApp();
  const statusQuery = useWeComChannelStatus();
  const saveApp = useSaveWeComChannelApp();
  const selfcheck = useWeComChannelSelfcheck();
  const testSend = useWeComChannelTestSend();
  const [form] = Form.useForm<WeComFormValues>();
  const [testForm] = Form.useForm<TestFormValues>();
  const [testResult, setTestResult] = useState<ChannelTestSendResult | null>(null);
  const [copyState, setCopyState] = useState('复制');

  const app = appQuery.data;
  const status = statusQuery.data;

  useEffect(() => {
    if (app) {
      form.setFieldsValue(toFormValues(app));
    }
  }, [app, form]);

  const submit = async (values: WeComFormValues) => {
    try {
      await saveApp.mutateAsync({
        name: values.name,
        corpId: values.corpId.trim(),
        agentId: Number(values.agentId),
        secret: values.secret?.trim() || undefined,
        token: values.token?.trim() || undefined,
        encodingAesKey: values.encodingAesKey?.trim() || undefined,
        publicBaseUrl: values.publicBaseUrl?.trim() || undefined,
        botName: values.botName?.trim() || undefined,
        welcomeText: values.welcomeText?.trim() || undefined,
        agentKey: values.agentKey?.trim() || 'default',
        unboundPolicy: values.unboundPolicy,
        autoBind: values.autoBind,
        groupAuthRequired: values.groupAuthRequired,
        allowedGroupIds: values.allowedGroupIds ?? [],
      });
      message.success('企业微信配置已保存，密钥已加密存储，变更已写入审计');
      form.setFieldsValue({ secret: undefined, token: undefined, encodingAesKey: undefined });
    } catch (error) {
      const detail = describeApiError(error);
      message.error(`${detail.title}：${detail.detail}`);
    }
  };

  const runSelfcheck = async () => {
    try {
      const result = await selfcheck.mutateAsync();
      const failed = result.checks.filter((check) => check.status === 'fail').length;
      if (failed > 0) {
        message.warning(`连接自检完成：${failed} 项失败，请查看检查明细`);
      } else {
        message.success('连接自检通过：access_token 与应用信息读取成功');
      }
    } catch (error) {
      const detail = describeApiError(error);
      message.error(`${detail.title}：${detail.detail}`);
    }
  };

  const submitTest = async (values: TestFormValues) => {
    if (!values.toUser?.trim() && !values.chatId?.trim()) {
      message.error('请填写 userid 或 chatid');
      return;
    }
    if (values.toUser?.trim() && values.chatId?.trim()) {
      message.error('userid 与 chatid 只能填写一个');
      return;
    }
    setTestResult(null);
    try {
      const result = await testSend.mutateAsync({
        toUser: values.toUser?.trim() || undefined,
        chatId: values.chatId?.trim() || undefined,
        format: values.format,
        text: values.text?.trim() || undefined,
      });
      setTestResult(result);
      if (result.sent) {
        message.success(`测试消息已发送，企业微信消息 ID：${result.providerMessageId}`);
      } else {
        message.error(`测试发送失败：${result.detail ?? result.code}`);
      }
    } catch (error) {
      const detail = describeApiError(error);
      message.error(`${detail.title}：${detail.detail}`);
    }
  };

  const copyCallback = async () => {
    if (!app?.callbackUrl) {
      return;
    }
    try {
      await navigator.clipboard.writeText(app.callbackUrl);
      setCopyState('已复制');
      window.setTimeout(() => setCopyState('复制'), 1500);
    } catch {
      setCopyState('复制失败');
    }
  };

  return (
    <div>
      <Space wrap className="mb16">
        <Button
          icon={<ReloadOutlined />}
          loading={appQuery.isFetching || statusQuery.isFetching}
          onClick={() => {
            void appQuery.refetch();
            void statusQuery.refetch();
          }}
        >
          刷新
        </Button>
        <Button
          icon={<ExperimentOutlined />}
          loading={selfcheck.isPending}
          disabled={!app?.configured}
          onClick={() => void runSelfcheck()}
        >
          连接自检
        </Button>
        <span className="muted">
          企业自建应用：URL 验证、消息验签解密、5 秒 ACK、身份映射与出站重试。
        </span>
      </Space>

      {appQuery.isLoading ? <LoadingBlock /> : null}
      {appQuery.isError ? (
        <ErrorState error={appQuery.error} onRetry={() => void appQuery.refetch()} />
      ) : null}

      {app ? (
        <div className="settings-grid">
          <Card
            className="surface-card"
            title={
              <Space>
                <WechatWorkOutlined />
                企业微信自建应用
              </Space>
            }
            extra={
              <Space size={6} wrap>
                <Tag color={channelStatusColor(app.status)}>{channelStatusLabel(app.status)}</Tag>
                <Tag color={app.encryptionKeyReady ? 'green' : 'red'}>
                  {app.encryptionKeyReady ? '凭据加密可用' : '缺少加密密钥'}
                </Tag>
              </Space>
            }
          >
            {!app.encryptionKeyReady ? (
              <Alert
                type="error"
                showIcon
                className="mb12"
                message="渠道密钥加密密钥未配置"
                description="请为 forge-channel-gateway 设置 FORGE_CHANNEL_ENCRYPTION_KEY（至少 16 位随机串）后再保存凭据。当前无法加密落库，渠道保持禁用。"
              />
            ) : null}
            {app.lastError ? (
              <Alert
                type="warning"
                showIcon
                className="mb12"
                message="最近一次连接异常"
                description={app.lastError}
              />
            ) : null}
            <Descriptions
              size="small"
              column={2}
              items={[
                {
                  key: 'callback',
                  label: '回调地址',
                  span: 2,
                  children: (
                    <Space.Compact style={{ width: '100%' }}>
                      <Input readOnly value={app.callbackUrl} className="mono" />
                      <Button icon={<CopyOutlined />} onClick={() => void copyCallback()}>
                        {copyState}
                      </Button>
                    </Space.Compact>
                  ),
                },
                {
                  key: 'corpId',
                  label: 'CorpID',
                  children: app.corpId ? (
                    <span className="mono">{app.corpId}</span>
                  ) : (
                    <span className="muted">未配置</span>
                  ),
                },
                {
                  key: 'agentId',
                  label: 'AgentId',
                  children: app.agentId ? <span className="mono">{app.agentId}</span> : <span className="muted">未配置</span>,
                },
                {
                  key: 'secret',
                  label: 'Secret',
                  children: app.secretConfigured ? (
                    <span className="mono">{app.secretMasked}</span>
                  ) : (
                    <span className="muted">未配置</span>
                  ),
                },
                {
                  key: 'token',
                  label: 'Token',
                  children: app.tokenConfigured ? (
                    <span className="mono">{app.tokenMasked}</span>
                  ) : (
                    <span className="muted">未配置，无法验签</span>
                  ),
                },
                {
                  key: 'aesKey',
                  label: 'EncodingAESKey',
                  children: app.encodingAesKeyConfigured ? (
                    <span className="mono">{app.encodingAesKeyMasked}</span>
                  ) : (
                    <span className="muted">未配置，无法解密</span>
                  ),
                },
                {
                  key: 'botName',
                  label: '机器人名称',
                  children: app.botName,
                },
                {
                  key: 'policy',
                  label: '未绑定策略',
                  children: unboundPolicyLabel(app.unboundPolicy),
                },
                {
                  key: 'autoBind',
                  label: '自动绑定',
                  children: app.autoBind ? '开启（工号→邮箱→手机号）' : '关闭（人工绑定）',
                },
                {
                  key: 'groupAuth',
                  label: '群授权',
                  children: app.groupAuthRequired ? '新群需管理员授权' : '新群自动授权',
                },
                {
                  key: 'lastEvent',
                  label: '最近事件',
                  children: formatDateTime(app.lastEventAt),
                },
                {
                  key: 'lastVerified',
                  label: '最近校验',
                  children: formatDateTime(app.lastVerifiedAt),
                },
              ]}
            />
            <div className="card-foot-note">
              企业微信后台「应用管理 → 接收消息 → 设置 API 接收」填写上方回调地址，并填入同一
              Token 与 EncodingAESKey。本地开发需通过内网穿透暴露
              <span className="mono"> 8084 </span>端口。Secret 只在保存时上传，读取接口不返回明文。
            </div>
          </Card>

          <Card
            className="surface-card"
            title="连接状态"
            extra={
              <Tag color={channelStatusColor(status?.status ?? app.status)}>
                {channelStatusLabel(status?.status ?? app.status)}
              </Tag>
            }
          >
            {statusQuery.isLoading ? <LoadingBlock rows={4} /> : null}
            {statusQuery.isError ? (
              <ErrorState error={statusQuery.error} onRetry={() => void statusQuery.refetch()} />
            ) : null}
            {status ? (
              <div className="channel-checks">
                {status.checks.map((check) => (
                  <div className="channel-check" key={check.key}>
                    <div className="channel-check-head">
                      {check.status === 'pass' ? (
                        <CheckCircleOutlined className="check-pass" />
                      ) : check.status === 'fail' ? (
                        <CloseCircleOutlined className="check-fail" />
                      ) : (
                        <ExperimentOutlined className="check-unknown" />
                      )}
                      <b>{check.label}</b>
                      <Tag
                        color={check.status === 'pass' ? 'green' : check.status === 'fail' ? 'red' : 'default'}
                      >
                        {CHANNEL_CHECK_STATUS_LABELS[check.status] ?? check.status}
                      </Tag>
                    </div>
                    <Typography.Text type="secondary">{check.detail}</Typography.Text>
                  </div>
                ))}
                <Divider className="mt12 mb12" />
                <Descriptions
                  size="small"
                  column={1}
                  items={[
                    { key: 'lastEvent', label: '最近事件', children: formatDateTime(status.lastEventAt) },
                    {
                      key: 'lastVerified',
                      label: '最近校验',
                      children: formatDateTime(status.lastVerifiedAt),
                    },
                    {
                      key: 'callback',
                      label: '回调地址',
                      children: <span className="mono">{status.callbackUrl}</span>,
                    },
                  ]}
                />
              </div>
            ) : null}
          </Card>
        </div>
      ) : null}

      <Card className="surface-card mt16" title="应用配置">
        <Form
          form={form}
          layout="vertical"
          onFinish={submit}
          requiredMark={false}
          initialValues={toFormValues(EMPTY_VIEW)}
        >
          <div className="form-grid">
            <Form.Item
              name="corpId"
              label="CorpID"
              rules={[
                { required: true, message: '请填写企业微信 CorpID' },
                { pattern: /^[A-Za-z0-9_-]{6,64}$/, message: 'CorpID 只能是 6-64 位字母数字、下划线或短横线' },
              ]}
            >
              <Input placeholder="ww1234567890abcdef" className="mono" />
            </Form.Item>
            <Form.Item
              name="agentId"
              label="AgentId"
              rules={[{ required: true, message: '请填写应用 AgentId' }]}
            >
              <InputNumber min={1} max={2147483647} style={{ width: '100%' }} placeholder="1000002" />
            </Form.Item>
            <Form.Item name="name" label="应用名称">
              <Input placeholder="企业微信自建应用" maxLength={64} />
            </Form.Item>
            <Form.Item name="secret" label="应用 Secret" extra="留空表示保持原值；保存后仅返回掩码">
              <Input.Password
                placeholder={app?.secretConfigured ? CONFIGURED_LABEL : '请输入应用 Secret'}
                autoComplete="new-password"
              />
            </Form.Item>
            <Form.Item name="token" label="回调 Token" extra="与企微后台「接收消息」中的 Token 一致">
              <Input.Password
                placeholder={app?.tokenConfigured ? CONFIGURED_LABEL : '请输入回调 Token'}
                autoComplete="new-password"
              />
            </Form.Item>
            <Form.Item
              name="encodingAesKey"
              label="EncodingAESKey"
              extra="43 位，与企微后台「接收消息」中的 EncodingAESKey 一致"
              rules={[
                {
                  validator: (_, value?: string) => {
                    if (!value || /^[A-Za-z0-9+/]{43}$/.test(value)) {
                      return Promise.resolve();
                    }
                    return Promise.reject(new Error('EncodingAESKey 必须是 43 位 Base64 字符'));
                  },
                },
              ]}
            >
              <Input.Password
                placeholder={app?.encodingAesKeyConfigured ? CONFIGURED_LABEL : '请输入 EncodingAESKey'}
                autoComplete="new-password"
              />
            </Form.Item>
            <Form.Item
              name="publicBaseUrl"
              label="回调地址前缀"
              extra="留空使用服务端 FORGE_CHANNEL_PUBLIC_BASE_URL；公网必须 HTTPS"
            >
              <Input placeholder="https://forge.example.com" className="mono" />
            </Form.Item>
            <Form.Item name="botName" label="机器人名称" extra="群聊 @ 该名称才会响应">
              <Input placeholder="Forge助手" maxLength={64} />
            </Form.Item>
            <Form.Item name="welcomeText" label="关注欢迎语" extra="留空使用默认欢迎语">
              <Input placeholder="你好，我是 Forge 助手" maxLength={300} />
            </Form.Item>
            <Form.Item name="agentKey" label="默认 Agent">
              <Input placeholder="default" maxLength={64} />
            </Form.Item>
            <Form.Item name="unboundPolicy" label="未绑定用户策略">
              <Select
                options={[
                  { value: 'guide', label: '引导绑定（推荐，未绑定不返回知识）' },
                  { value: 'public_only', label: '仅公共知识（当前按引导处理）' },
                  { value: 'open', label: '开放提问（仅演示，可能泄露租户知识）' },
                ]}
              />
            </Form.Item>
            <Form.Item name="autoBind" label="自动绑定身份" valuePropName="checked">
              <Switch checkedChildren="开" unCheckedChildren="关" />
            </Form.Item>
            <Form.Item name="groupAuthRequired" label="新群需要授权" valuePropName="checked">
              <Switch checkedChildren="开" unCheckedChildren="关" />
            </Form.Item>
            <Form.Item
              name="allowedGroupIds"
              label="允许的群 ChatId"
              extra="留空表示不限制；填写后仅这些群可提问"
            >
              <Select mode="tags" tokenSeparators={[',', ' ']} placeholder="wr_xxx" />
            </Form.Item>
          </div>
          <Space>
            <Button
              type="primary"
              htmlType="submit"
              icon={<SaveOutlined />}
              loading={saveApp.isPending}
              disabled={!app?.encryptionKeyReady}
            >
              保存配置
            </Button>
            <span className="muted">保存操作会写入 audit 日志，不包含密钥内容。</span>
          </Space>
        </Form>
      </Card>

      <Card className="surface-card mt16" title="测试发送">
        <Alert
          type="info"
          showIcon
          className="mb12"
          message="测试发送会真实调用企业微信接口"
          description="需要 CorpID / AgentId / Secret 已配置，并填写接收人的 userid 或群 chatid。群聊不支持模板卡片，会自动降级为 markdown。"
        />
        <Form
          form={testForm}
          layout="inline"
          onFinish={submitTest}
          requiredMark={false}
          initialValues={{ format: 'text' }}
        >
          <Form.Item name="toUser" label="userid">
            <Input placeholder="zhangsan" className="mono" style={{ width: 200 }} />
          </Form.Item>
          <Form.Item name="chatId" label="chatid">
            <Input placeholder="wr_xxx" className="mono" style={{ width: 200 }} />
          </Form.Item>
          <Form.Item name="format" label="格式">
            <Select
              style={{ width: 150 }}
              options={[
                { value: 'text', label: '文本' },
                { value: 'markdown', label: 'Markdown' },
                { value: 'template_card', label: '模板卡片' },
              ]}
            />
          </Form.Item>
          <Form.Item name="text" label="文案">
            <Input placeholder="Forge 渠道自检" style={{ width: 220 }} maxLength={2000} />
          </Form.Item>
          <Form.Item>
            <Button
              type="primary"
              htmlType="submit"
              icon={<SendOutlined />}
              loading={testSend.isPending}
              disabled={!app?.secretConfigured}
            >
              发送测试
            </Button>
          </Form.Item>
        </Form>
        {testResult ? (
          <Alert
            className="mt12"
            type={testResult.sent ? 'success' : 'error'}
            showIcon
            message={testResult.sent ? '测试消息已发送' : '测试消息发送失败'}
            description={
              <Space direction="vertical" size={2}>
                <span>
                  接收类型：{testResult.receiveIdType} · 耗时：{testResult.latencyMs} ms
                </span>
                {testResult.providerMessageId ? (
                  <span className="mono">企业微信消息 ID：{testResult.providerMessageId}</span>
                ) : null}
                {testResult.detail ? <span>{testResult.detail}</span> : null}
                {testResult.code ? <span className="mono">错误码：{testResult.code}</span> : null}
              </Space>
            }
          />
        ) : null}
      </Card>

      <Card className="surface-card mt16" title="接入说明">
        <ul className="plain-list">
          <li>
            企业微信管理后台创建「自建应用」，记录 <code>CorpID</code>、<code>AgentId</code>、
            <code>Secret</code>，并在「接收消息」中生成 <code>Token</code> 与{' '}
            <code>EncodingAESKey</code>。
          </li>
          <li>
            回调按 <code>GET</code> 校验 URL（验签 + 解密 echostr）与 <code>POST</code> 接收消息事件；
            验签或 receiveid 失败一律拒绝，重复事件按 MsgId 幂等，乱序消息直接丢弃。
          </li>
          <li>
            身份映射优先使用通讯录「别名」作为工号，其次企业邮箱、手机号；离职或禁用状态直接拒绝，并解除原绑定。
          </li>
          <li>
            出站消息（文本 / Markdown / 模板卡片）先落 <code>ch.outbound_message</code>，失败按
            1s/5s/30s 退避重试，最终失败置 <code>dead</code> 并写审计，不会假报成功。
          </li>
          <li>不接个人微信非官方机器人；所有查询仍走租户上下文与 RLS，权限沿用渠道管理员规则。</li>
        </ul>
      </Card>
    </div>
  );
}

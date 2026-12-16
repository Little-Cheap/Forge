import { useEffect, useState } from 'react';
import {
  ApiOutlined,
  CheckCircleOutlined,
  CloseCircleOutlined,
  CopyOutlined,
  ExperimentOutlined,
  ReloadOutlined,
  SaveOutlined,
  SendOutlined,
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
  Select,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import { describeApiError } from '@/api/client';
import {
  useChannelApp,
  useChannelSelfcheck,
  useChannelStatus,
  useChannelTestSend,
  useSaveChannelApp,
} from '@/api/queries';
import type { ChannelAppView, ChannelTestSendResult } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { ErrorState, LoadingBlock } from '@/components/StateBlocks';
import { formatDateTime } from '@/lib/format';
import {
  CHANNEL_CHECK_STATUS_LABELS,
  channelStatusColor,
  channelStatusLabel,
  unboundPolicyLabel,
} from '@/lib/labels';

interface ChannelFormValues {
  name?: string;
  appId: string;
  appSecret?: string;
  encryptKey?: string;
  verificationToken?: string;
  publicBaseUrl?: string;
  autoBind: boolean;
  unboundPolicy: 'guide' | 'public_only' | 'open';
  groupAuthRequired: boolean;
  allowedGroupIds?: string[];
  agentKey?: string;
}

interface TestFormValues {
  openId?: string;
  chatId?: string;
  text?: string;
}

const CONFIGURED_LABEL = '已配置（留空不修改）';

function toFormValues(app: ChannelAppView): ChannelFormValues {
  return {
    name: app.name,
    appId: app.appId ?? '',
    appSecret: undefined,
    encryptKey: undefined,
    verificationToken: undefined,
    publicBaseUrl: app.publicBaseUrl ?? '',
    autoBind: app.autoBind,
    unboundPolicy: app.unboundPolicy ?? 'guide',
    groupAuthRequired: app.groupAuthRequired,
    allowedGroupIds: app.allowedGroupIds ?? [],
    agentKey: app.agentKey,
  };
}

export function ChannelPage() {
  const { message } = App.useApp();
  const appQuery = useChannelApp();
  const statusQuery = useChannelStatus();
  const saveApp = useSaveChannelApp();
  const selfcheck = useChannelSelfcheck();
  const testSend = useChannelTestSend();
  const [form] = Form.useForm<ChannelFormValues>();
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

  const submit = async (values: ChannelFormValues) => {
    try {
      await saveApp.mutateAsync({
        name: values.name,
        appId: values.appId.trim(),
        appSecret: values.appSecret?.trim() || undefined,
        encryptKey: values.encryptKey?.trim() || undefined,
        verificationToken: values.verificationToken?.trim() || undefined,
        publicBaseUrl: values.publicBaseUrl?.trim() || undefined,
        autoBind: values.autoBind,
        unboundPolicy: values.unboundPolicy,
        groupAuthRequired: values.groupAuthRequired,
        allowedGroupIds: values.allowedGroupIds ?? [],
        agentKey: values.agentKey?.trim() || 'default',
      });
      message.success('飞书应用配置已保存，密钥已加密存储，变更已写入审计');
      form.setFieldsValue({ appSecret: undefined, encryptKey: undefined, verificationToken: undefined });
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
        message.success('连接自检通过：飞书令牌与机器人信息读取成功');
      }
    } catch (error) {
      const detail = describeApiError(error);
      message.error(`${detail.title}：${detail.detail}`);
    }
  };

  const submitTest = async (values: TestFormValues) => {
    if (!values.openId?.trim() && !values.chatId?.trim()) {
      message.error('请填写 open_id 或 chat_id');
      return;
    }
    setTestResult(null);
    try {
      const result = await testSend.mutateAsync({
        openId: values.openId?.trim() || undefined,
        chatId: values.chatId?.trim() || undefined,
        text: values.text?.trim() || undefined,
      });
      setTestResult(result);
      if (result.sent) {
        message.success(`测试消息已发送，飞书消息 ID：${result.providerMessageId}`);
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
      <PageHeader
        title="渠道配置"
        description="飞书自建应用接入：事件订阅、身份映射、问答与工单通知。密钥按租户加密保存，控制台只展示掩码；缺少真实凭据时渠道保持安全禁用。"
        actions={
          <Space wrap>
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
          </Space>
        }
      />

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
                <ApiOutlined />
                飞书自建应用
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
                  key: 'appId',
                  label: 'App ID',
                  children: app.appId ? <span className="mono">{app.appId}</span> : <span className="muted">未配置</span>,
                },
                {
                  key: 'secret',
                  label: 'App Secret',
                  children: app.appSecretConfigured ? (
                    <span className="mono">{app.appSecretMasked}</span>
                  ) : (
                    <span className="muted">未配置</span>
                  ),
                },
                {
                  key: 'encryptKey',
                  label: 'Encrypt Key',
                  children: app.encryptKeyConfigured ? (
                    <span className="mono">{app.encryptKeyMasked}</span>
                  ) : (
                    <span className="muted">未配置，无法解密事件</span>
                  ),
                },
                {
                  key: 'verificationToken',
                  label: 'Verification Token',
                  children: app.verificationTokenConfigured ? (
                    <span className="mono">{app.verificationTokenMasked}</span>
                  ) : (
                    <span className="muted">未配置，无法校验回调</span>
                  ),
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
              飞书开放平台「事件订阅」请填写上方回调地址；本地开发需通过内网穿透暴露
              <span className="mono"> 8084 </span>端口。密钥只在保存时上传，读取接口不返回明文。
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
                    { key: 'callback', label: '回调地址', children: <span className="mono">{status.callbackUrl}</span> },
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
          initialValues={toFormValues({
            accountKey: 'feishu',
            name: '飞书自建应用',
            appId: null,
            status: 'not_configured',
            configured: false,
            enabled: false,
            appSecretConfigured: false,
            encryptKeyConfigured: false,
            verificationTokenConfigured: false,
            appSecretMasked: null,
            encryptKeyMasked: null,
            verificationTokenMasked: null,
            callbackUrl: '',
            publicBaseUrl: null,
            encryptionKeyReady: true,
            autoBind: true,
            unboundPolicy: 'guide',
            groupAuthRequired: false,
            allowedGroupIds: [],
            agentKey: 'default',
            lastEventAt: null,
            lastVerifiedAt: null,
            lastError: null,
            updatedAt: null,
          })}
        >
          <div className="form-grid">
            <Form.Item
              name="appId"
              label="App ID"
              rules={[
                { required: true, message: '请填写飞书 App ID' },
                { pattern: /^cli_[A-Za-z0-9]{6,64}$/, message: 'App ID 必须以 cli_ 开头，后接 6-64 位字母数字' },
              ]}
            >
              <Input placeholder="cli_xxxxxxxxxxxxxxxx" className="mono" />
            </Form.Item>
            <Form.Item name="name" label="应用名称">
              <Input placeholder="飞书自建应用" maxLength={64} />
            </Form.Item>
            <Form.Item name="appSecret" label="App Secret" extra="留空表示保持原值；保存后仅返回掩码">
              <Input.Password
                placeholder={app?.appSecretConfigured ? CONFIGURED_LABEL : '请输入 App Secret'}
                autoComplete="new-password"
              />
            </Form.Item>
            <Form.Item name="encryptKey" label="Encrypt Key" extra="用于事件解密与验签，飞书后台生成">
              <Input.Password
                placeholder={app?.encryptKeyConfigured ? CONFIGURED_LABEL : '请输入 Encrypt Key'}
                autoComplete="new-password"
              />
            </Form.Item>
            <Form.Item name="verificationToken" label="Verification Token" extra="用于 URL 校验与无加密回调校验">
              <Input.Password
                placeholder={
                  app?.verificationTokenConfigured ? CONFIGURED_LABEL : '请输入 Verification Token'
                }
                autoComplete="new-password"
              />
            </Form.Item>
            <Form.Item
              name="publicBaseUrl"
              label="回调地址前缀"
              extra="留空使用服务端 FORGE_CHANNEL_PUBLIC_BASE_URL；公网必须 HTTPS"
              rules={[
                {
                  validator: (_, value?: string) => {
                    if (!value || value.startsWith('https://') || value.startsWith('http://localhost') || value.startsWith('http://127.0.0.1')) {
                      return Promise.resolve();
                    }
                    return Promise.reject(new Error('必须使用 HTTPS（本地可用 http://localhost）'));
                  },
                },
              ]}
            >
              <Input placeholder="https://forge.example.com" className="mono" />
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
            <Form.Item name="allowedGroupIds" label="允许的群 ID" extra="留空表示不限制；填写后仅这些群可提问">
              <Select mode="tags" tokenSeparators={[',', ' ']} placeholder="oc_xxx" />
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
          message="测试发送会真实调用飞书开放接口"
          description="需要 App ID / App Secret 已配置，并填写接收人的 open_id 或群 chat_id。未配置凭据时后端会直接拒绝，不会伪造成功。"
        />
        <Form form={testForm} layout="inline" onFinish={submitTest} requiredMark={false}>
          <Form.Item name="openId" label="open_id">
            <Input placeholder="ou_xxx" className="mono" style={{ width: 240 }} />
          </Form.Item>
          <Form.Item name="chatId" label="chat_id">
            <Input placeholder="oc_xxx" className="mono" style={{ width: 240 }} />
          </Form.Item>
          <Form.Item name="text" label="文案">
            <Input placeholder="Forge 渠道自检" style={{ width: 260 }} maxLength={200} />
          </Form.Item>
          <Form.Item>
            <Button
              type="primary"
              htmlType="submit"
              icon={<SendOutlined />}
              loading={testSend.isPending}
              disabled={!app?.appSecretConfigured}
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
                  <span className="mono">飞书消息 ID：{testResult.providerMessageId}</span>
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
            飞书开放平台创建「企业自建应用」，开启机器人能力，订阅事件：
            <code> im.message.receive_v1</code>、<code>im.chat.member.bot.added_v1</code>、
            <code> im.chat.member.bot.deleted_v1</code>、<code>card.action.trigger</code>。
          </li>
          <li>
            身份映射优先级为工号 → 企业邮箱 → 手机号，匹配平台活跃用户；未匹配只返回引导卡，不回答知识。
          </li>
          <li>
            群聊必须 @机器人 才响应；进程内记录群授权状态，后续可在工单工作台按群 ID 管理。
          </li>
          <li>
            出站消息先落 <code>ch.outbound_message</code> 再发送，失败按 1s/5s/30s 退避重试；进程重启后
            未发送的成功率依赖后续 Outbox Worker。
          </li>
        </ul>
      </Card>
    </div>
  );
}

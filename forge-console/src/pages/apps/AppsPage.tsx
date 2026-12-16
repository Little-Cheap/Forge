import { useEffect, useMemo, useState } from 'react';
import { PlusOutlined, ReloadOutlined, RocketOutlined } from '@ant-design/icons';
import {
  Alert,
  App,
  Button,
  Card,
  Form,
  Input,
  Modal,
  Select,
  Space,
  Steps,
  Switch,
  Table,
  Tag,
  Tooltip,
} from 'antd';
import type { TableColumnsType } from 'antd';
import { Link, useNavigate } from 'react-router-dom';
import { ApiError, describeApiError } from '@/api/client';
import { useAppTemplates, useApps, useCreateApp } from '@/api/queries';
import type { AppTriggerView, AppView, CreateAppRequest } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState } from '@/components/StateBlocks';
import { VERSION_STATUS_COLORS, VERSION_STATUS_LABELS, pageTypeLabel } from '@/lib/apps';
import { formatDateTime } from '@/lib/format';
import { ROLE_LABELS } from '@/lib/labels';

const ROLE_OPTIONS = Object.entries(ROLE_LABELS)
  .map(([value, label]) => ({ value, label }))
  .concat([
    { value: 'member', label: '普通成员' },
    { value: 'operator', label: '运营' },
  ]);

interface TriggerFormValue {
  type: string;
  key: string;
  config: string;
  enabled: boolean;
}

interface WizardValues {
  key: string;
  name: string;
  description?: string;
  templateKey: string;
  pageType: string;
  agentRef?: string;
  knowledgeBaseRef?: string;
  visibility: 'private' | 'roles' | 'tenant';
  roles: string[];
  allowAnonymous: boolean;
  triggers: TriggerFormValue[];
}

const STEP_FIELDS: (keyof WizardValues)[][] = [
  ['key', 'name', 'description'],
  ['templateKey', 'pageType', 'agentRef', 'knowledgeBaseRef'],
  ['visibility', 'roles', 'allowAnonymous'],
  ['triggers'],
  [],
];

function defaultTriggerOptions(triggers: AppTriggerView[]): TriggerFormValue[] {
  return triggers.map((trigger) => ({
    type: trigger.type,
    key: trigger.key,
    config: JSON.stringify(trigger.config ?? {}, null, 2),
    enabled: trigger.enabled !== false,
  }));
}

export function AppsPage() {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const appsQuery = useApps();
  const templatesQuery = useAppTemplates();
  const createApp = useCreateApp();
  const [form] = Form.useForm<WizardValues>();
  const [open, setOpen] = useState(false);
  const [step, setStep] = useState(0);
  const templateKey = Form.useWatch('templateKey', form);
  const visibility = Form.useWatch('visibility', form);
  const selectedTemplate = useMemo(
    () => templatesQuery.data?.find((template) => template.key === templateKey),
    [templateKey, templatesQuery.data],
  );

  useEffect(() => {
    if (!open) {
      return;
    }
    const first = templatesQuery.data?.[0];
    form.setFieldsValue({
      key: '',
      name: '',
      description: '',
      templateKey: first?.key,
      pageType: first?.pageType,
      agentRef: '',
      knowledgeBaseRef: '',
      visibility: 'tenant',
      roles: [],
      allowAnonymous: false,
      triggers: first ? defaultTriggerOptions(first.defaultTriggers) : [],
    });
    setStep(0);
  }, [form, open, templatesQuery.data]);

  const onTemplateChange = (nextKey: string) => {
    const template = templatesQuery.data?.find((item) => item.key === nextKey);
    if (template) {
      form.setFieldsValue({
        pageType: template.pageType,
        triggers: defaultTriggerOptions(template.defaultTriggers),
      });
    }
  };

  const next = async () => {
    try {
      await form.validateFields(STEP_FIELDS[step]);
      setStep((current) => current + 1);
    } catch {
      // 校验错误由 Form 展示
    }
  };

  const submit = async () => {
    try {
      await form.validateFields();
    } catch {
      return;
    }
    const values = form.getFieldsValue(true) as WizardValues;
    const triggers: AppTriggerView[] = [];
    for (const [index, trigger] of (values.triggers ?? []).entries()) {
      let config: Record<string, unknown>;
      try {
        config = trigger.config?.trim() ? JSON.parse(trigger.config) : {};
        if (config === null || typeof config !== 'object' || Array.isArray(config)) {
          throw new Error('config 必须是 JSON 对象');
        }
      } catch (error) {
        message.error(
          `第 ${index + 1} 个触发器配置不是合法 JSON 对象：${
            error instanceof Error ? error.message : ''
          }`,
        );
        return;
      }
      triggers.push({
        type: trigger.type,
        key: trigger.key.trim(),
        config,
        enabled: trigger.enabled,
      });
    }
    const request: CreateAppRequest = {
      key: values.key.trim(),
      name: values.name.trim(),
      description: values.description?.trim() || undefined,
      templateKey: values.templateKey,
      pageType: values.pageType,
      agentRef: values.agentRef?.trim() || undefined,
      knowledgeBaseRef: values.knowledgeBaseRef?.trim() || undefined,
      visibility: values.visibility,
      roles: values.roles ?? [],
      allowAnonymous: values.allowAnonymous,
      triggers,
      changelog: '由控制台创建向导生成',
    };
    try {
      const detail = await createApp.mutateAsync(request);
      message.success('应用已创建并生成 v1 草稿，可在详情页预览与发布');
      setOpen(false);
      navigate(`/apps/${detail.app.id}`);
    } catch (error) {
      const detail = describeApiError(error);
      const fieldErrors =
        error instanceof ApiError
          ? error.fieldErrors.map((field) => `${field.field}: ${field.message}`).join('；')
          : '';
      message.error(`${detail.title}：${detail.detail}${fieldErrors ? `（${fieldErrors}）` : ''}`);
    }
  };

  const columns: TableColumnsType<AppView> = [
    {
      title: '应用',
      key: 'app',
      width: 300,
      render: (_value, record) => (
        <div>
          <Link to={`/apps/${record.id}`}>
            <b>{record.name}</b>
          </Link>
          <div className="mono muted">{record.key}</div>
        </div>
      ),
    },
    {
      title: '模板',
      dataIndex: 'templateKey',
      key: 'templateKey',
      width: 140,
      render: (value: string | null) => <code>{value ?? '—'}</code>,
    },
    {
      title: '状态',
      dataIndex: 'status',
      key: 'status',
      width: 90,
      render: (value: string) => (
        <Tag color={value === 'active' ? 'green' : 'default'}>{value === 'active' ? '启用' : '已归档'}</Tag>
      ),
    },
    {
      title: '最新版本',
      key: 'latestVersion',
      width: 150,
      render: (_value, record) =>
        record.latestVersion ? (
          <Space size={4}>
            <span>v{record.latestVersion}</span>
            <Tag color={VERSION_STATUS_COLORS[record.latestVersionStatus ?? 'draft']}>
              {VERSION_STATUS_LABELS[record.latestVersionStatus ?? ''] ?? record.latestVersionStatus}
            </Tag>
          </Space>
        ) : (
          '—'
        ),
    },
    {
      title: '部署次数',
      dataIndex: 'deploymentCount',
      key: 'deploymentCount',
      width: 100,
      render: (value: number) => <span className="mono-cell">{value}</span>,
    },
    {
      title: '更新时间',
      dataIndex: 'updatedAt',
      key: 'updatedAt',
      width: 180,
      render: (value: string | null) => <span className="mono-cell">{formatDateTime(value)}</span>,
    },
    {
      title: '操作',
      key: 'actions',
      width: 160,
      render: (_value, record) => (
        <Space size={4}>
          <Link to={`/apps/${record.id}`}>详情</Link>
          <Tooltip title="进入详情后可预览、发布与部署">
            <Link to={`/apps/${record.id}?deploy=1`}>
              <RocketOutlined /> 部署
            </Link>
          </Tooltip>
        </Space>
      ),
    },
  ];

  return (
    <div>
      <PageHeader
        title="应用"
        description="把已有 Agent/知识库、页面、权限与触发器组合成应用；版本不可变，部署通过驱动落地并做健康检查。"
        actions={
          <Space wrap>
            <Button
              icon={<ReloadOutlined />}
              loading={appsQuery.isFetching}
              onClick={() => void appsQuery.refetch()}
            >
              刷新
            </Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
              创建应用
            </Button>
          </Space>
        }
      />

      <Alert
        type="info"
        showIcon
        className="state-alert"
        message="真实部署能力"
        description="dev/staging 使用本地驱动：写入静态产物并启动真实进程，健康检查通过后才切路由；prod 使用 K8s 驱动：只生成 Deployment/Service/Ingress/ConfigMap/Secret 清单，未连接集群时会明确标记「仅生成清单」，不会显示为发布成功。"
      />

      {appsQuery.isError ? (
        <div className="mt16">
          <ErrorState error={appsQuery.error} onRetry={() => void appsQuery.refetch()} />
        </div>
      ) : null}

      <Card
        className="surface-card mt16"
        title="应用列表"
        extra={<Tag>{appsQuery.data?.length ?? 0} 个应用</Tag>}
        styles={{ body: { padding: 0 } }}
      >
        <Table<AppView>
          rowKey="id"
          columns={columns}
          dataSource={appsQuery.data ?? []}
          loading={appsQuery.isLoading}
          pagination={false}
          scroll={{ x: 1000 }}
          locale={{
            emptyText: (
              <EmptyState
                title="还没有应用"
                description="用创建向导选择模板、Agent/知识库、页面类型、权限与触发器；创建后自动生成 v1 草稿。"
                endpoint="GET /api/v1/apps"
                action={
                  <Button type="primary" onClick={() => setOpen(true)}>
                    创建第一个应用
                  </Button>
                }
              />
            ),
          }}
        />
      </Card>

      <Modal
        title="创建应用"
        open={open}
        onCancel={() => setOpen(false)}
        width={760}
        footer={null}
        destroyOnHidden
      >
        <Steps
          size="small"
          current={step}
          className="mt16"
          items={[
            { title: '基础信息' },
            { title: '能力与页面' },
            { title: '权限' },
            { title: '触发器' },
            { title: '确认' },
          ]}
        />
        <Form form={form} layout="vertical" className="mt16" requiredMark={false}>
          <div style={{ display: step === 0 ? 'block' : 'none' }}>
            <Form.Item
              name="key"
              label="应用 Key"
              extra="小写字母开头，3-32 位，允许数字与 -；创建后不可修改"
              rules={[
                { required: true, message: '请输入应用 key' },
                {
                  pattern: /^[a-z][a-z0-9-]{2,31}$/,
                  message: 'key 需匹配 ^[a-z][a-z0-9-]{2,31}$',
                },
              ]}
            >
              <Input placeholder="例如 sales-copilot" />
            </Form.Item>
            <Form.Item
              name="name"
              label="应用名称"
              rules={[{ required: true, message: '请输入应用名称' }]}
            >
              <Input placeholder="例如 销售助手" />
            </Form.Item>
            <Form.Item name="description" label="描述">
              <Input.TextArea rows={3} placeholder="应用面向谁、解决什么问题" />
            </Form.Item>
          </div>

          <div style={{ display: step === 1 ? 'block' : 'none' }}>
            <Form.Item
              name="templateKey"
              label="创建模板"
              rules={[{ required: true, message: '请选择模板' }]}
            >
              <Select
                onChange={onTemplateChange}
                options={(templatesQuery.data ?? []).map((template) => ({
                  value: template.key,
                  label: `${template.name} · ${template.description}`,
                }))}
              />
            </Form.Item>
            <Alert
              type="info"
              showIcon
              className="state-alert"
              message={selectedTemplate?.name ?? '模板'}
              description={selectedTemplate?.description ?? '选择模板后自动生成页面、权限与触发器结构。'}
            />
            <Form.Item
              name="pageType"
              label="页面类型"
              rules={[{ required: true, message: '请选择页面类型' }]}
            >
              <Select
                options={[
                  { value: 'chat', label: pageTypeLabel('chat') },
                  { value: 'form', label: pageTypeLabel('form') },
                  { value: 'ticket', label: pageTypeLabel('ticket') },
                ]}
              />
            </Form.Item>
            <Form.Item
              name="agentRef"
              label="Agent 引用（可选）"
              extra="只允许引用同租户、已发布的 Agent；留空则只提供入口页"
            >
              <Input placeholder="agent key，例如 sales-agent" />
            </Form.Item>
            <Form.Item
              name="knowledgeBaseRef"
              label="知识库引用（可选）"
              extra="知识库属于运行时域，保存时不做存在性校验，部署前请在知识库页确认"
            >
              <Input placeholder="知识库 ID 或 kb:<id>" />
            </Form.Item>
          </div>

          <div style={{ display: step === 2 ? 'block' : 'none' }}>
            <Form.Item
              name="visibility"
              label="可见范围"
              rules={[{ required: true, message: '请选择可见范围' }]}
            >
              <Select
                options={[
                  { value: 'tenant', label: '同租户成员' },
                  { value: 'roles', label: '指定角色' },
                  { value: 'private', label: '仅负责人' },
                ]}
              />
            </Form.Item>
            <Form.Item
              name="roles"
              label="可访问角色"
              rules={[
                {
                  validator: (_rule, value: string[]) =>
                    visibility === 'roles' && (!value || value.length === 0)
                      ? Promise.reject(new Error('可见范围为指定角色时至少选择一个角色'))
                      : Promise.resolve(),
                },
              ]}
            >
              <Select mode="multiple" allowClear options={ROLE_OPTIONS} placeholder="选择角色" />
            </Form.Item>
            <Form.Item
              name="allowAnonymous"
              label="允许匿名访问"
              valuePropName="checked"
              extra="开发态身份由请求头模拟；生产由 Ingress/网关注入身份后生效"
            >
              <Switch disabled={visibility === 'private'} checkedChildren="允许" unCheckedChildren="禁止" />
            </Form.Item>
          </div>

          <div style={{ display: step === 3 ? 'block' : 'none' }}>
            <Alert
              type="warning"
              showIcon
              className="state-alert"
              message="触发器只登记定义，不伪造触发执行"
              description="Webhook 需配置 auth=hmac；定时触发器需 5/6 段 cron；渠道触发器需 ref。发布后写入 cp.app_trigger，实际接收与签名校验在后续接入。"
            />
            <Form.List name="triggers">
              {(fields, { add, remove }) => (
                <div>
                  {fields.map((field) => (
                    <Card key={field.key} size="small" className="mt12" title={`触发器 ${field.name + 1}`}>
                      <Space align="start" wrap>
                        <Form.Item
                          name={[field.name, 'type']}
                          label="类型"
                          rules={[{ required: true, message: '必填' }]}
                        >
                          <Select
                            style={{ width: 140 }}
                            options={[
                              { value: 'webhook', label: 'Webhook' },
                              { value: 'schedule', label: '定时' },
                              { value: 'channel', label: '渠道' },
                              { value: 'event', label: '平台事件' },
                            ]}
                          />
                        </Form.Item>
                        <Form.Item
                          name={[field.name, 'key']}
                          label="Key"
                          rules={[
                            { required: true, message: '必填' },
                            {
                              pattern: /^[a-z][a-z0-9-]{1,31}$/,
                              message: '小写字母开头，2-32 位',
                            },
                          ]}
                        >
                          <Input style={{ width: 180 }} placeholder="例如 form-submit" />
                        </Form.Item>
                        <Form.Item
                          name={[field.name, 'enabled']}
                          label="启用"
                          valuePropName="checked"
                        >
                          <Switch size="small" />
                        </Form.Item>
                      </Space>
                      <Form.Item
                        name={[field.name, 'config']}
                        label="配置（JSON 对象）"
                        extra='webhook: {"auth":"hmac"}；schedule: {"cron":"0 9 * * 1","timezone":"Asia/Shanghai"}；channel: {"ref":"feishu:sales-bot"}'
                        rules={[
                          {
                            validator: (_rule, value: string) => {
                              if (!value?.trim()) {
                                return Promise.resolve();
                              }
                              try {
                                const parsed: unknown = JSON.parse(value);
                                return parsed !== null &&
                                  typeof parsed === 'object' &&
                                  !Array.isArray(parsed)
                                  ? Promise.resolve()
                                  : Promise.reject(new Error('必须是 JSON 对象'));
                              } catch {
                                return Promise.reject(new Error('不是合法 JSON'));
                              }
                            },
                          },
                        ]}
                      >
                        <Input.TextArea className="json-input" rows={3} spellCheck={false} />
                      </Form.Item>
                      <Button size="small" type="link" danger onClick={() => remove(field.name)}>
                        删除触发器
                      </Button>
                    </Card>
                  ))}
                  <Button className="mt12" type="dashed" onClick={() => add({ type: 'webhook', key: '', config: '{"auth":"hmac"}', enabled: true })}>
                    添加触发器
                  </Button>
                </div>
              )}
            </Form.List>
          </div>

          <div style={{ display: step === 4 ? 'block' : 'none' }}>
            {selectedTemplate ? (
              <Alert
                type="success"
                showIcon
                message="确认创建"
                description={
                  <div>
                    <div>模板：{selectedTemplate.name}</div>
                    <div>页面类型：{pageTypeLabel(form.getFieldValue('pageType') ?? '')}</div>
                    <div>
                      可见范围：
                      {form.getFieldValue('visibility') === 'tenant'
                        ? '同租户成员'
                        : form.getFieldValue('visibility') === 'roles'
                          ? '指定角色'
                          : '仅负责人'}
                    </div>
                    <div>
                      Agent：{form.getFieldValue('agentRef') || '未绑定'}；知识库：
                      {form.getFieldValue('knowledgeBaseRef') || '未绑定'}
                    </div>
                    <div>触发器：{(form.getFieldValue('triggers') ?? []).length} 个</div>
                    <div>创建后生成 v1 草稿，校验通过后发布，再部署到 dev 验证。</div>
                  </div>
                }
              />
            ) : null}
          </div>
        </Form>

        <div className="mt16" style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
          {step > 0 ? <Button onClick={() => setStep((current) => current - 1)}>上一步</Button> : null}
          {step < 4 ? (
            <Button type="primary" onClick={() => void next()}>
              下一步
            </Button>
          ) : (
            <Button type="primary" loading={createApp.isPending} onClick={() => void submit()}>
              创建应用
            </Button>
          )}
        </div>
      </Modal>
    </div>
  );
}

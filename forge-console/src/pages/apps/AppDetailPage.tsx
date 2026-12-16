import { useEffect, useMemo, useState } from 'react';
import {
  CheckCircleOutlined,
  CloudUploadOutlined,
  EyeOutlined,
  PlusOutlined,
  ReloadOutlined,
  RollbackOutlined,
  SafetyCertificateOutlined,
} from '@ant-design/icons';
import {
  Alert,
  App,
  Button,
  Card,
  Descriptions,
  Drawer,
  Empty,
  Form,
  Input,
  List,
  Modal,
  Popconfirm,
  Select,
  Space,
  Switch,
  Table,
  Tag,
  Tooltip,
} from 'antd';
import type { TableColumnsType } from 'antd';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { ApiError, apiGet, describeApiError } from '@/api/client';
import {
  useApp,
  useAppPreview,
  useCreateAppVersion,
  useDeployApp,
  usePublishAppVersion,
  useRollbackDeployment,
  useUpdateAppAccess,
  useValidateAppVersion,
} from '@/api/queries';
import type {
  AppDeploymentView,
  AppRouteView,
  AppValidationView,
  AppVersionView,
  DeployAppRequest,
  UpdateAppAccessPolicyRequest,
} from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { ErrorState } from '@/components/StateBlocks';
import {
  DEPLOYMENT_STATUS_COLORS,
  DEPLOYMENT_STATUS_LABELS,
  ENVIRONMENT_LABELS,
  VERSION_STATUS_COLORS,
  VERSION_STATUS_LABELS,
  VISIBILITY_LABELS,
  pageTypeLabel,
  specSummary,
  triggerSummary,
} from '@/lib/apps';
import { formatDateTime } from '@/lib/format';
import { ROLE_LABELS } from '@/lib/labels';

const ROLE_OPTIONS = Object.entries(ROLE_LABELS)
  .map(([value, label]) => ({ value, label }))
  .concat([
    { value: 'member', label: '普通成员' },
    { value: 'operator', label: '运营' },
  ]);

interface AccessCheckResult {
  allowed: boolean;
  reason: string;
  visibility: string;
  requiredRoles: string[];
}

function healthSummary(deployment: AppDeploymentView): string {
  const health = deployment.health ?? {};
  if (health.healthy === true) {
    const code = health.statusCode ? ` HTTP ${String(health.statusCode)}` : '';
    return `健康${code}`;
  }
  if (health.applied === false) {
    return '未下发集群';
  }
  if (deployment.status === 'rendered') {
    return '仅生成清单';
  }
  return deployment.status === 'failed' ? '健康检查未通过' : '—';
}

function fieldErrorsOf(error: unknown): string {
  if (error instanceof ApiError && error.fieldErrors.length) {
    return `（${error.fieldErrors.map((field) => `${field.field}: ${field.message}`).join('；')}）`;
  }
  return '';
}

export function AppDetailPage() {
  const { message } = App.useApp();
  const { id } = useParams();
  const appId = id ?? '';
  const [searchParams] = useSearchParams();
  const appQuery = useApp(appId);
  const detail = appQuery.data;
  const createVersion = useCreateAppVersion(appId);
  const validateVersion = useValidateAppVersion(appId);
  const publishVersion = usePublishAppVersion(appId);
  const deployApp = useDeployApp(appId);
  const rollback = useRollbackDeployment(appId);
  const updateAccess = useUpdateAppAccess(appId);
  const [deployForm] = Form.useForm<DeployAppRequest>();
  const [accessForm] = Form.useForm<UpdateAppAccessPolicyRequest>();

  const [deployOpen, setDeployOpen] = useState(searchParams.get('deploy') === '1');
  const [versionModalOpen, setVersionModalOpen] = useState(false);
  const [versionChangelog, setVersionChangelog] = useState('');
  const [previewVersion, setPreviewVersion] = useState<number | null>(null);
  const [validation, setValidation] = useState<{ version: number; result: AppValidationView } | null>(
    null,
  );
  const [accessCheck, setAccessCheck] = useState<AccessCheckResult | null>(null);
  const [accessChecking, setAccessChecking] = useState(false);
  const preview = useAppPreview(appId, previewVersion);

  const publishedVersions = useMemo(
    () => (detail?.versions ?? []).filter((version) => version.status === 'published'),
    [detail?.versions],
  );
  const latestPublished = publishedVersions[0];

  useEffect(() => {
    if (deployOpen && latestPublished) {
      deployForm.setFieldsValue({ environment: 'dev', version: latestPublished.version });
    }
  }, [deployForm, deployOpen, latestPublished]);

  useEffect(() => {
    if (!detail) {
      return;
    }
    const policy = detail.accessPolicy;
    accessForm.setFieldsValue({
      visibility: (policy.visibility as UpdateAppAccessPolicyRequest['visibility']) ?? 'tenant',
      roles: policy.roles ?? [],
      allowAnonymous: policy.allowAnonymous,
    });
  }, [accessForm, detail]);

  if (appQuery.isError) {
    return <ErrorState error={appQuery.error} onRetry={() => void appQuery.refetch()} />;
  }
  if (!detail) {
    return <Card loading />;
  }

  const app = detail.app;
  const summary = specSummary(detail.versions[0]?.spec);

  const runValidate = async (version: AppVersionView) => {
    try {
      const result = await validateVersion.mutateAsync(version.version);
      setValidation({ version: version.version, result });
    } catch (error) {
      const parsed = describeApiError(error);
      message.error(`${parsed.title}：${parsed.detail}`);
    }
  };

  const runPublish = async (version: AppVersionView) => {
    try {
      await publishVersion.mutateAsync(version.version);
      message.success(`v${version.version} 已发布，旧版本自动标记为 deprecated`);
    } catch (error) {
      const parsed = describeApiError(error);
      message.error(`${parsed.title}：${parsed.detail}${fieldErrorsOf(error)}`);
    }
  };

  const runDeploy = async () => {
    try {
      const values = await deployForm.validateFields();
      const result = await deployApp.mutateAsync(values);
      setDeployOpen(false);
      if (result.status === 'active') {
        message.success(`v${result.version} 部署成功，访问地址已切流`);
      } else if (result.status === 'rendered') {
        message.warning('K8s 清单已生成，但未连接集群下发；未标记为发布成功');
      } else {
        message.error(`部署失败：${result.failureReason ?? '未知原因'}`);
      }
    } catch (error) {
      const parsed = describeApiError(error);
      message.error(`${parsed.title}：${parsed.detail}${fieldErrorsOf(error)}`);
    }
  };

  const runRollback = async (deployment: AppDeploymentView) => {
    try {
      const target = detail?.deployments.find((item) => item.id === deployment.previousId);
      await rollback.mutateAsync(deployment.id);
      message.success(
        target ? `已回滚到 v${target.version} 的部署（${target.environment}）` : '已回滚到上一部署',
      );
    } catch (error) {
      const parsed = describeApiError(error);
      message.error(`${parsed.title}：${parsed.detail}`);
    }
  };

  const runCreateVersion = async () => {
    try {
      const created = await createVersion.mutateAsync(versionChangelog.trim() || undefined);
      setVersionModalOpen(false);
      setVersionChangelog('');
      message.success(`已创建 v${created.version} 草稿，内容克隆自上一版本`);
      setPreviewVersion(created.version);
    } catch (error) {
      const parsed = describeApiError(error);
      message.error(`${parsed.title}：${parsed.detail}`);
    }
  };

  const runAccessCheck = async () => {
    setAccessChecking(true);
    try {
      setAccessCheck(await apiGet<AccessCheckResult>(`/api/v1/apps/${appId}/access-check`));
    } catch (error) {
      const parsed = describeApiError(error);
      message.error(`${parsed.title}：${parsed.detail}`);
    } finally {
      setAccessChecking(false);
    }
  };

  const saveAccess = async () => {
    try {
      const values = await accessForm.validateFields();
      await updateAccess.mutateAsync(values);
      message.success('访问策略已保存，变更写入审计；新请求立即按新策略校验');
    } catch (error) {
      const parsed = describeApiError(error);
      message.error(`${parsed.title}：${parsed.detail}`);
    }
  };

  const versionColumns: TableColumnsType<AppVersionView> = [
    {
      title: '版本',
      dataIndex: 'version',
      key: 'version',
      width: 80,
      render: (value: number) => <b>v{value}</b>,
    },
    {
      title: '状态',
      dataIndex: 'status',
      key: 'status',
      width: 100,
      render: (value: string) => (
        <Tag color={VERSION_STATUS_COLORS[value]}>{VERSION_STATUS_LABELS[value] ?? value}</Tag>
      ),
    },
    {
      title: '摘要',
      dataIndex: 'bundleDigest',
      key: 'bundleDigest',
      width: 140,
      render: (value: string | null) =>
        value ? <Tooltip title={value}>{<code>{value.slice(0, 12)}…</code>}</Tooltip> : '—',
    },
    {
      title: '页面 / 权限',
      key: 'spec',
      render: (_value, record) => {
        const item = specSummary(record.spec);
        return (
          <div>
            <div>{item.pages}</div>
            <div className="muted">
              {item.visibility} · 角色 {item.roles}
            </div>
          </div>
        );
      },
    },
    {
      title: '变更说明',
      dataIndex: 'changelog',
      key: 'changelog',
      render: (value: string | null) => value ?? '—',
    },
    {
      title: '发布时间',
      dataIndex: 'publishedAt',
      key: 'publishedAt',
      width: 170,
      render: (value: string | null) => <span className="mono-cell">{formatDateTime(value)}</span>,
    },
    {
      title: '操作',
      key: 'actions',
      width: 220,
      render: (_value, record) => (
        <Space size={4}>
          <Button size="small" type="link" icon={<EyeOutlined />} onClick={() => setPreviewVersion(record.version)}>
            预览
          </Button>
          <Button size="small" type="link" onClick={() => void runValidate(record)}>
            校验
          </Button>
          {record.status === 'draft' ? (
            <Popconfirm
              title={`发布 v${record.version}`}
              description="发布后版本不可修改，旧发布版本标记为 deprecated。"
              okText="发布"
              cancelText="取消"
              onConfirm={() => void runPublish(record)}
            >
              <Button size="small" type="link" icon={<CloudUploadOutlined />}>
                发布
              </Button>
            </Popconfirm>
          ) : null}
        </Space>
      ),
    },
  ];

  const deploymentColumns: TableColumnsType<AppDeploymentView> = [
    {
      title: '环境',
      dataIndex: 'environment',
      key: 'environment',
      width: 140,
      render: (value: string) => <span>{ENVIRONMENT_LABELS[value] ?? value}</span>,
    },
    {
      title: '版本',
      dataIndex: 'version',
      key: 'version',
      width: 80,
      render: (value: number) => <b>v{value}</b>,
    },
    {
      title: '驱动',
      dataIndex: 'driver',
      key: 'driver',
      width: 90,
      render: (value: string) => <code>{value}</code>,
    },
    {
      title: '状态',
      dataIndex: 'status',
      key: 'status',
      width: 120,
      render: (value: string) => (
        <Tag color={DEPLOYMENT_STATUS_COLORS[value]}>{DEPLOYMENT_STATUS_LABELS[value] ?? value}</Tag>
      ),
    },
    {
      title: '健康',
      key: 'health',
      width: 130,
      render: (_value, record) => (
        <Tooltip title={JSON.stringify(record.health ?? {})}>
          <span>{healthSummary(record)}</span>
        </Tooltip>
      ),
    },
    {
      title: '访问地址',
      dataIndex: 'accessUrl',
      key: 'accessUrl',
      render: (value: string | null) =>
        value ? (
          <a href={value} target="_blank" rel="noreferrer">
            {value}
          </a>
        ) : (
          '—'
        ),
    },
    {
      title: '失败原因',
      dataIndex: 'failureReason',
      key: 'failureReason',
      render: (value: string | null) => (value ? <span className="danger-text">{value}</span> : '—'),
    },
    {
      title: '时间',
      dataIndex: 'createdAt',
      key: 'createdAt',
      width: 170,
      render: (value: string | null) => <span className="mono-cell">{formatDateTime(value)}</span>,
    },
    {
      title: '操作',
      key: 'actions',
      width: 110,
      render: (_value, record) =>
        record.previousId && record.status === 'active' ? (
          <Popconfirm
            title="回滚到上一版本"
            description="将重新启动上一部署单元并健康检查，成功后切回旧路由。"
            okText="回滚"
            cancelText="取消"
            onConfirm={() => void runRollback(record)}
          >
            <Button size="small" type="link" icon={<RollbackOutlined />} loading={rollback.isPending}>
              回滚
            </Button>
          </Popconfirm>
        ) : (
          '—'
        ),
    },
  ];

  const routeColumns: TableColumnsType<AppRouteView> = [
    {
      title: '环境',
      dataIndex: 'environment',
      key: 'environment',
      width: 120,
      render: (value: string) => ENVIRONMENT_LABELS[value] ?? value,
    },
    {
      title: '路径',
      dataIndex: 'path',
      key: 'path',
      render: (value: string) => <code>{value}</code>,
    },
    {
      title: '状态',
      dataIndex: 'status',
      key: 'status',
      width: 100,
      render: (value: string) => (
        <Tag color={value === 'active' ? 'green' : 'default'}>{value === 'active' ? '生效' : '未生效'}</Tag>
      ),
    },
    {
      title: '访问地址',
      dataIndex: 'accessUrl',
      key: 'accessUrl',
      render: (value: string) => (
        <a href={value} target="_blank" rel="noreferrer">
          {value}
        </a>
      ),
    },
    {
      title: '更新时间',
      dataIndex: 'updatedAt',
      key: 'updatedAt',
      width: 170,
      render: (value: string | null) => <span className="mono-cell">{formatDateTime(value)}</span>,
    },
  ];

  return (
    <div>
      <PageHeader
        title={app.name}
        description={`${app.key} · 模板 ${app.templateKey ?? '—'} · ${app.status === 'active' ? '启用' : '已归档'}`}
        actions={
          <Space wrap>
            <Tooltip title="重新拉取应用详情">
              <Button
                icon={<ReloadOutlined />}
                loading={appQuery.isFetching}
                onClick={() => void appQuery.refetch()}
              >
                刷新
              </Button>
            </Tooltip>
            <Button icon={<PlusOutlined />} onClick={() => setVersionModalOpen(true)}>
              新建版本
            </Button>
            <Tooltip title={latestPublished ? '部署已发布版本' : '需要先发布一个版本'}>
              <Button
                type="primary"
                icon={<CloudUploadOutlined />}
                disabled={!latestPublished}
                onClick={() => setDeployOpen(true)}
              >
                一键部署
              </Button>
            </Tooltip>
          </Space>
        }
      />

      <Alert
        type="info"
        showIcon
        className="state-alert"
        message="发布与部署是两步"
        description="版本发布只冻结不可变定义；部署会由驱动生成产物并执行健康检查，只有健康通过才切换访问路由。prod 驱动只生成 K8s 清单，不会假报成功。"
      />

      <Card className="surface-card mt16" title="生命周期与能力">
        <Descriptions column={3} size="small">
          <Descriptions.Item label="最新版本">
            {detail.versions[0]
              ? `v${detail.versions[0].version} · ${VERSION_STATUS_LABELS[detail.versions[0].status] ?? detail.versions[0].status}`
              : '—'}
          </Descriptions.Item>
          <Descriptions.Item label="页面">{summary.pages}</Descriptions.Item>
          <Descriptions.Item label="环境">{summary.environments}</Descriptions.Item>
          <Descriptions.Item label="可见范围">{summary.visibility}</Descriptions.Item>
          <Descriptions.Item label="可访问角色">{summary.roles}</Descriptions.Item>
          <Descriptions.Item label="触发器">
            {detail.triggers.length ? detail.triggers.map(triggerSummary).join('；') : '—'}
          </Descriptions.Item>
          <Descriptions.Item label="负责人">
            <span className="mono">{app.ownerId}</span>
          </Descriptions.Item>
          <Descriptions.Item label="创建时间">{formatDateTime(app.createdAt)}</Descriptions.Item>
          <Descriptions.Item label="更新时间">{formatDateTime(app.updatedAt)}</Descriptions.Item>
        </Descriptions>
      </Card>

      <Card
        className="surface-card mt16"
        title="版本与发布"
        extra={<Tag>{detail.versions.length} 个版本</Tag>}
        styles={{ body: { padding: 0 } }}
      >
        <Table<AppVersionView>
          rowKey="id"
          columns={versionColumns}
          dataSource={detail.versions}
          pagination={false}
          scroll={{ x: 1100 }}
          locale={{ emptyText: <Empty description="暂无版本" /> }}
        />
      </Card>

      <Card
        className="surface-card mt16"
        title="部署与回滚"
        extra={<Tag>{detail.deployments.length} 条记录</Tag>}
        styles={{ body: { padding: 0 } }}
      >
        <Table<AppDeploymentView>
          rowKey="id"
          columns={deploymentColumns}
          dataSource={detail.deployments}
          pagination={{ pageSize: 8, hideOnSinglePage: true }}
          scroll={{ x: 1280 }}
          locale={{ emptyText: <Empty description="尚未部署；发布版本后可一键部署" /> }}
        />
      </Card>

      <Card className="surface-card mt16" title="访问设置">
        <Form form={accessForm} layout="vertical" onFinish={() => void saveAccess()}>
          <Space align="start" wrap size="large">
            <Form.Item
              name="visibility"
              label="可见范围"
              rules={[{ required: true, message: '请选择可见范围' }]}
              style={{ minWidth: 200 }}
            >
              <Select
                options={[
                  { value: 'tenant', label: VISIBILITY_LABELS.tenant },
                  { value: 'roles', label: VISIBILITY_LABELS.roles },
                  { value: 'private', label: VISIBILITY_LABELS.private },
                ]}
              />
            </Form.Item>
            <Form.Item name="roles" label="可访问角色" style={{ minWidth: 280 }}>
              <Select mode="multiple" allowClear options={ROLE_OPTIONS} placeholder="选择角色" />
            </Form.Item>
            <Form.Item name="allowAnonymous" label="允许匿名" valuePropName="checked">
              <Switch checkedChildren="允许" unCheckedChildren="禁止" />
            </Form.Item>
          </Space>
          <Space wrap>
            <Button type="primary" htmlType="submit" loading={updateAccess.isPending}>
              保存访问策略
            </Button>
            <Button
              icon={<SafetyCertificateOutlined />}
              loading={accessChecking}
              onClick={() => void runAccessCheck()}
            >
              用当前身份检查
            </Button>
          </Space>
          {accessCheck ? (
            <Alert
              className="mt16"
              type={accessCheck.allowed ? 'success' : 'warning'}
              showIcon
              icon={accessCheck.allowed ? <CheckCircleOutlined /> : undefined}
              message={accessCheck.allowed ? '当前身份可访问' : '当前身份被拒绝'}
              description={`visibility=${accessCheck.visibility}；reason=${accessCheck.reason}；所需角色=${
                accessCheck.requiredRoles.join('、') || '—'
              }`}
            />
          ) : null}
        </Form>

        <div className="mt16">
          <Table<AppRouteView>
            rowKey="id"
            size="small"
            columns={routeColumns}
            dataSource={detail.routes}
            pagination={false}
            locale={{ emptyText: <Empty description="暂无生效路由；成功部署后自动创建" /> }}
          />
        </div>
      </Card>

      <Modal
        title="新建版本"
        open={versionModalOpen}
        onCancel={() => setVersionModalOpen(false)}
        onOk={() => void runCreateVersion()}
        okText="创建草稿"
        cancelText="取消"
        confirmLoading={createVersion.isPending}
      >
        <p className="muted">新版本会克隆当前最新版本的完整定义，创建后可更新草稿再发布。</p>
        <Input.TextArea
          rows={3}
          value={versionChangelog}
          onChange={(event) => setVersionChangelog(event.target.value)}
          placeholder="变更说明（可选），会写入版本记录"
        />
      </Modal>

      <Modal
        title="一键部署"
        open={deployOpen}
        onCancel={() => setDeployOpen(false)}
        onOk={() => void runDeploy()}
        okText="开始部署"
        cancelText="取消"
        confirmLoading={deployApp.isPending}
      >
        <Form form={deployForm} layout="vertical">
          <Form.Item
            name="environment"
            label="目标环境"
            rules={[{ required: true, message: '请选择环境' }]}
            extra="dev/staging 使用本地驱动（真实进程 + 健康检查）；prod 使用 K8s 驱动（只生成清单，未连接集群）"
          >
            <Select
              options={[
                { value: 'dev', label: ENVIRONMENT_LABELS.dev },
                { value: 'staging', label: ENVIRONMENT_LABELS.staging },
                { value: 'prod', label: ENVIRONMENT_LABELS.prod },
              ]}
            />
          </Form.Item>
          <Form.Item
            name="version"
            label="版本"
            rules={[{ required: true, message: '请选择已发布版本' }]}
            extra="只允许部署 published 版本；发布后版本不可变"
          >
            <Select
              options={publishedVersions.map((version) => ({
                value: version.version,
                label: `v${version.version} · ${version.changelog ?? '无变更说明'}`,
              }))}
            />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title={validation ? `v${validation.version} 校验结果` : '校验结果'}
        open={Boolean(validation)}
        onCancel={() => setValidation(null)}
        footer={<Button onClick={() => setValidation(null)}>关闭</Button>}
        width={640}
      >
        {validation ? (
          <div>
            <Alert
              type={validation.result.valid ? 'success' : 'error'}
              showIcon
              message={validation.result.valid ? '可发布' : '存在阻断发布的错误'}
              description={
                validation.result.valid ? 'warning 会随版本保留并在部署记录中展示。' : '修正后重新校验。'
              }
            />
            <List
              className="mt16"
              size="small"
              dataSource={validation.result.issues}
              locale={{ emptyText: '没有发现问题' }}
              renderItem={(issue) => (
                <List.Item>
                  <Space align="start">
                    <Tag color={issue.level === 'error' ? 'red' : 'gold'}>
                      {issue.level === 'error' ? '错误' : '警告'}
                    </Tag>
                    <div>
                      <div>
                        <code>{issue.field}</code> · {issue.code}
                      </div>
                      <div className="muted">{issue.message}</div>
                    </div>
                  </Space>
                </List.Item>
              )}
            />
          </div>
        ) : null}
      </Modal>

      <Drawer
        title={preview.data ? `${preview.data.appName} · v${preview.data.version} 预览` : '应用预览'}
        width={760}
        open={previewVersion !== null}
        onClose={() => setPreviewVersion(null)}
        destroyOnHidden
      >
        {preview.isError ? (
          <ErrorState error={preview.error} onRetry={() => void preview.refetch()} />
        ) : (
          <>
            <Alert
              type="info"
              showIcon
              message="预览使用与部署相同的渲染器"
              description="预览不启动进程、不写路由；页面不含任意脚本，表单提交按钮保持禁用。"
            />
            {preview.data?.warnings?.length ? (
              <Alert
                className="mt12"
                type="warning"
                showIcon
                message={`${preview.data.warnings.length} 条警告`}
                description={preview.data.warnings.map((issue) => issue.message).join('；')}
              />
            ) : null}
            <div className="mt16 app-preview-frame">
              {preview.data ? (
                <iframe title="应用预览" sandbox="" srcDoc={preview.data.html} />
              ) : (
                <Card loading />
              )}
            </div>
            <div className="mt16 muted">
              部署后访问地址为 <code>/apps/{preview.data?.appKey ?? app.key}</code>，由平台先校验访问策略再代取页面。
            </div>
          </>
        )}
      </Drawer>

      {detail.versions[0] ? (
        <div className="mt16 muted">
          最新定义页面：
          {detail.versions[0].spec.spec.pages.map((page) => pageTypeLabel(page.type)).join('、')} ·{' '}
          <Link to="/settings/audit">查看应用审计</Link>
        </div>
      ) : null}
    </div>
  );
}
